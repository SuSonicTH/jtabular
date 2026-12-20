package net.weichware.jtable.grid;

import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;

/** Editable base-table row source backing the virtual grid. */
public final class TableSource {

    private final TableRef ref;
    private final TableMeta meta;

    public TableSource(TableMeta meta) {
        this.meta = meta;
        this.ref = meta.ref();
    }

    public static TableSource load(Workspace workspace, TableRef ref) {
        return new TableSource(workspace.loadTable(ref));
    }

    public TableRef ref() {
        return ref;
    }

    public TableMeta meta() {
        return meta;
    }

    public boolean isEditable() {
        return true;
    }

    public String displayName() {
        return ref.displayName();
    }
}
