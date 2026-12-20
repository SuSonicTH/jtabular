package net.weichware.jtable.grid;

import com.formdev.flatlaf.FlatDarkLaf;
import com.formdev.flatlaf.FlatLightLaf;
import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.swing.SwingUtilities;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Path;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class GridUiHeadlessTest {

    @Test
    void headerRendererPaintsLightDarkWithSortPriorityAndFilterGlyphAndHitZones() throws Exception {
        assertThat(HeaderRenderer.isFilterHit(100, 79)).isTrue();
        assertThat(HeaderRenderer.isFilterHit(100, 78)).isTrue();
        assertThat(HeaderRenderer.isFilterHit(100, 77)).isFalse();
        assertThat(HeaderRenderer.isFilterHit(10, 0)).isTrue();

        for (boolean dark : new boolean[]{false, true}) {
            AtomicReference<BufferedImage> ref = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> {
                if (dark) {
                    FlatDarkLaf.setup();
                } else {
                    FlatLightLaf.setup();
                }
                HeaderRenderer renderer = new HeaderRenderer(null);
                renderer.setFont(new java.awt.Font("Dialog", java.awt.Font.PLAIN, 12));
                renderer.setSize(180, 26);
                renderer.setState("A very long header name", SortDirection.ASC, 2, true);
                Dimension pref = renderer.getPreferredSize();
                BufferedImage image = new BufferedImage(180, 26, BufferedImage.TYPE_INT_ARGB);
                Graphics2D g = image.createGraphics();
                renderer.paint(g);
                g.dispose();
                ref.set(image);
                assertThat(pref.height).isGreaterThanOrEqualTo(26);
            });
            BufferedImage image = ref.get();
            int background = image.getRGB(1, 1);
            int nonBackground = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    if (image.getRGB(x, y) != background) {
                        nonBackground++;
                    }
                }
            }
            assertThat(nonBackground).as("painted header pixels dark=" + dark).isGreaterThan(200);
        }
    }

    @Test
    void virtualTableModelPendingEditsSurviveChunkEvictionAndReadOnlyColumnsRejectEditing(@TempDir Path root)
            throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        Workspace ws = Workspace.createInMemory(locator, store);
        try {
            ws.withConnection(c -> {
                try (Statement st = c.createStatement()) {
                    st.execute("CREATE TABLE t(id INT PRIMARY KEY, v VARCHAR(30), doc CLOB)");
                }
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO t VALUES (?, ?, ?)")) {
                    for (int i = 0; i < 9000; i++) {
                        ps.setInt(1, i);
                        ps.setString(2, "v" + i);
                        ps.setString(3, "clob" + i);
                        ps.addBatch();
                        if (i % 1000 == 999) {
                            ps.executeBatch();
                        }
                    }
                    ps.executeBatch();
                }
                return null;
            });
            TableMeta meta = ws.loadTable(new TableRef("PUBLIC", "T"));
            AtomicReference<VirtualTableModel> modelRef = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> {
                VirtualTableModel model = new VirtualTableModel(
                        new VirtualTableModel.WorkspaceHolder(ws, meta, Runnable::run),
                        new VirtualTableModel.Listener() {
                            @Override
                            public void onRefreshStarted() {
                            }

                            @Override
                            public void onRefreshComplete(int rowCount, String error) {
                            }

                            @Override
                            public void onError(String message) {
                            }
                        }, () -> true);
                model.controller().refreshAndAwait(FilterSet.empty(), List.of());
                modelRef.set(model);
            });
            VirtualTableModel model = modelRef.get();
            assertThat(model.getRowCount()).isEqualTo(9000);
            assertThat(model.getColumnCount()).isEqualTo(3);
            assertThat(model.getColumnName(1)).isEqualTo("V");
            // Wait for row 0 chunk to load, then check editability and mark a pending edit.
            Object firstValue = awaitModelValue(model, 0, 1, "v0");
            assertThat(firstValue).isEqualTo("v0");
            assertThat(model.isCellEditable(0, 0)).isTrue(); // PK editable text
            assertThat(model.isCellEditable(0, 2)).isFalse(); // CLOB read-only
            RowIdentity identity = model.identityAt(0);
            assertThat(identity.keyColumns()).containsExactly("ID");
            model.markPending(identity, "V", "pending-value");
            assertThat(model.isPending(0, 1)).isTrue();
            assertThat(model.getValueAt(0, 1)).isEqualTo("pending-value");
            assertThat(model.isCellEditable(0, 1)).isFalse(); // concurrent edit blocked
            assertThat(model.pendingCount()).isEqualTo(1);

            // Load enough other chunks to evict chunk 0 from the LRU cache; pending value remains.
            for (int chunk = 1; chunk <= 34; chunk++) {
                int row = chunk * GridTuning.CHUNK_SIZE;
                awaitModelValue(model, row, 0, row);
            }
            Object pendingAfterEvict = awaitModelValue(model, 0, 1, "pending-value");
            assertThat(pendingAfterEvict).isEqualTo("pending-value");
            model.clearPending(identity, "V");
            Object reverted = awaitModelValue(model, 0, 1, "v0");
            assertThat(reverted).isEqualTo("v0");
            assertThat(model.isCellEditable(0, 1)).isTrue();
            model.close();
        } finally {
            ws.close();
            store.close();
        }
    }

    private static Object awaitModelValue(VirtualTableModel model, int row, int col, Object expected) throws Exception {
        long deadline = System.currentTimeMillis() + 15_000;
        Object value = null;
        while (System.currentTimeMillis() < deadline) {
            AtomicReference<Object> ref = new AtomicReference<>();
            SwingUtilities.invokeAndWait(() -> ref.set(model.getValueAt(row, col)));
            value = ref.get();
            if (value != null && (expected == null || value.equals(expected))) {
                return value;
            }
            Thread.sleep(5);
        }
        throw new AssertionError("Timed out waiting for model value; last=" + value);
    }
}
