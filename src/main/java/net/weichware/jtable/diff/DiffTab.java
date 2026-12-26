package net.weichware.jtable.diff;

import net.weichware.jtable.app.AppContext;
import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import javax.swing.JPanel;
import java.awt.BorderLayout;
import java.awt.Color;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/**
 * One open table-diff tab: read-only result grid, Configure/Refresh snapshot semantics,
 * definition save state and close-prompt support. Never marks the project dirty on refresh.
 */
public final class DiffTab {

    private final AppContext context;
    private final Workspace workspace;
    private final JPanel component = new JPanel(new BorderLayout());
    private DiffResultSession result;
    private DiffGridPanel gridPanel;
    private TableRef anchor;
    private String definitionName;
    private DiffConfig savedSnapshot;
    private DiffConfig currentConfig;
    private boolean disposed;
    private volatile DiffCancellation activeCancel;
    private long refreshSeq;

    public DiffTab(AppContext context, DiffResultSession result, DiffSetupController.TabState state) {
        this.context = context;
        this.workspace = context.workspace();
        this.result = result;
        this.anchor = state.anchor();
        this.definitionName = state.name() == null ? "" : state.name();
        this.savedSnapshot = state.savedSnapshot();
        this.currentConfig = state.config();
        this.gridPanel = createPanel(result);
        component.add(gridPanel, BorderLayout.CENTER);
    }

    private DiffGridPanel createPanel(DiffResultSession session) {
        DisplayFormats formats = context.displayFormats();
        if (formats == null) {
            try {
                formats = workspace.displayFormats();
            } catch (RuntimeException e) {
                formats = DisplayFormats.defaults();
            }
        }
        DiffGridPanel panel = new DiffGridPanel(session, formats,
                runnable -> {
                    try {
                        workspace.submitFetch(() -> {
                            runnable.run();
                            return null;
                        });
                    } catch (RuntimeException e) {
                        Thread fallback = new Thread(runnable, "jt-diff-fetch");
                        fallback.setDaemon(true);
                        fallback.start();
                    }
                },
                message -> {
                    if (context.window() != null) {
                        context.window().setStatusMessage(message);
                    }
                });
        panel.setDark(context.window() != null && context.window().isDarkTheme());
        panel.configureButton().addActionListener(e -> {
            if (!disposed && !result.isCloseRequested() && context.window() != null) {
                context.window().configureDiffTab(this);
            }
        });
        panel.refreshButton().addActionListener(e -> refresh());
        return panel;
    }

    public JPanel component() {
        return component;
    }

    public DiffGridPanel gridPanel() {
        return gridPanel;
    }

    public DiffResultSession result() {
        return result;
    }

    public DiffConfig config() {
        return currentConfig;
    }

    public DiffConfig savedSnapshot() {
        return savedSnapshot;
    }

    public TableRef anchor() {
        return anchor;
    }

    public String definitionName() {
        return definitionName;
    }

    public DiffSetupController.TabState tabState() {
        return new DiffSetupController.TabState(anchor, definitionName, savedSnapshot, currentConfig);
    }

    /** Called when the saved definition behind this tab is deleted: tab becomes a draft. */
    public void definitionDeleted() {
        savedSnapshot = null;
    }

    /** Reflects a definition rename committed elsewhere without closing/reopening the tab. */
    public void renamedTo(String newName) {
        if (savedSnapshot != null && newName != null && !newName.isBlank()) {
            definitionName = newName.trim();
        }
    }

    public boolean isModified() {
        return savedSnapshot != null && currentConfig != null
                && !currentConfig.sameStructure(savedSnapshot);
    }

    public boolean isDraft() {
        return savedSnapshot == null;
    }

    public String title() {
        if (definitionName != null && !definitionName.isBlank() && savedSnapshot != null) {
            return "Diff: " + definitionName + (isModified() ? " *" : "");
        }
        if (currentConfig != null && currentConfig.sourceA() != null && currentConfig.sourceB() != null) {
            return "Diff: " + currentConfig.sourceA().displayName() + " vs " + currentConfig.sourceB().displayName();
        }
        return "Diff";
    }

    public String tooltip() {
        if (currentConfig == null || currentConfig.sourceA() == null || currentConfig.sourceB() == null) {
            return "Table diff";
        }
        return currentConfig.sourceA().displayName() + " vs " + currentConfig.sourceB().displayName();
    }

    public boolean isDisposed() {
        return disposed;
    }

    public void applyDarkTheme(boolean dark) {
        if (gridPanel != null) {
            gridPanel.setDark(dark);
        }
    }

    public void dispose() {
        disposeInternal();
    }

    private void cancelRefresh() {
        refreshSeq++;
        DiffCancellation cancel = activeCancel;
        activeCancel = null;
        if (cancel != null) {
            cancel.cancel();
        }
    }

    private void disposeInternal() {
        if (disposed) {
            return;
        }
        disposed = true;
        cancelRefresh();
        if (gridPanel != null) {
            gridPanel.dispose();
        }
        if (result != null) {
            result.dispose();
        }
    }

    /** Lifecycle cleanup discards unsaved definition edits silently. */
    public void disposeForLifecycle() {
        disposeInternal();
    }

    /** Replaces old result after Configure Apply succeeds; keeps old until then. */
    public void applyConfiguredResult(DiffResultSession newResult, DiffSetupController.TabState state) {
        if (disposed) {
            newResult.dispose();
            return;
        }
        cancelRefresh();
        DiffResultSession oldResult = result;
        DiffGridPanel oldPanel = gridPanel;
        result = newResult;
        anchor = state.anchor();
        definitionName = state.name() == null ? "" : state.name();
        savedSnapshot = state.savedSnapshot();
        currentConfig = state.config();
        DiffGridPanel newPanel = createPanel(newResult);
        component.removeAll();
        gridPanel = newPanel;
        component.add(newPanel, BorderLayout.CENTER);
        component.revalidate();
        component.repaint();
        if (oldPanel != null) {
            oldPanel.dispose();
        }
        if (oldResult != null) {
            oldResult.dispose();
        }
    }

    /** True when the tab's current Table A still matches the loaded definition anchor. */
    public boolean canSaveDefinition() {
        return savedSnapshot != null && anchor != null && currentConfig != null
                && currentConfig.sourceA() != null
                && anchor.schema().equalsIgnoreCase(currentConfig.sourceA().table().schema())
                && anchor.name().equalsIgnoreCase(currentConfig.sourceA().table().name())
                && definitionName != null && !definitionName.isBlank()
                && DiffDefinition.validateName(definitionName) == null;
    }

    /** Saves a loaded modified definition immediately; returns false if not savable. */
    public boolean saveDefinition() {
        if (!canSaveDefinition()) {
            return false;
        }
        try {
            DiffConfig normalized = DiffConfigValidator.normalize(currentConfig);
            DiffDefinition definition = new DiffDefinition(anchor, definitionName, normalized);
            DiffDefinitionRepository.save(workspace, definition);
            savedSnapshot = normalized;
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** Recomputes the current tab configuration in the background, keeping old on failure/cancel. */
    public void refresh() {
        if (disposed || activeCancel != null) {
            return;
        }
        DiffConfig snapshot;
        try {
            snapshot = DiffConfigValidator.normalize(currentConfig);
        } catch (RuntimeException e) {
            reportRefreshError(e.getMessage());
            return;
        }
        DiffCancellation cancel = new DiffCancellation();
        long seq = ++refreshSeq;
        activeCancel = cancel;
        long generation = workspace.generation();
        try {
            workspace.submitFetch(() -> {
                PreparedDiff prepared = null;
                try {
                    prepared = DiffEngine.stage(workspace, snapshot, cancel, null);
                    if (prepared.keyProblem() != null) {
                        prepared.close();
                        throw new StorageException("Key problem: " + prepared.keyProblem().message()
                                + " — use Configure… to resolve keys");
                    }
                    DiffResultSession next = prepared.complete(cancel, null);
                    javax.swing.SwingUtilities.invokeLater(() -> {
                        boolean current = seq == refreshSeq && activeCancel == cancel;
                        if (current) {
                            activeCancel = null;
                        }
                        if (!current || disposed || cancel.isCancelled()
                                || workspace.generation() != generation
                                || workspace != context.workspace()) {
                            next.dispose();
                            return;
                        }
                        replaceResultKeepingIdentity(next);
                    });
                } catch (CancellationException e) {
                    if (prepared != null) {
                        prepared.close();
                    }
                } catch (Throwable e) {
                    if (prepared != null) {
                        prepared.close();
                    }
                    javax.swing.SwingUtilities.invokeLater(() -> {
                        boolean current = seq == refreshSeq && activeCancel == cancel;
                        if (current) {
                            activeCancel = null;
                        }
                        if (current && !disposed && !cancel.isCancelled()) {
                            reportRefreshError(e.getMessage());
                        }
                    });
                }
                return null;
            });
        } catch (RuntimeException e) {
            if (activeCancel == cancel) {
                activeCancel = null;
            }
            if (seq == refreshSeq && !disposed) {
                reportRefreshError(e.getMessage());
            }
        }
    }

    private void replaceResultKeepingIdentity(DiffResultSession next) {
        DiffResultSession oldResult = result;
        DiffGridPanel oldPanel = gridPanel;
        result = next;
        DiffGridPanel newPanel = createPanel(next);
        component.removeAll();
        gridPanel = newPanel;
        component.add(newPanel, BorderLayout.CENTER);
        component.revalidate();
        component.repaint();
        if (oldPanel != null) {
            oldPanel.dispose();
        }
        if (oldResult != null) {
            oldResult.dispose();
        }
        if (context.window() != null) {
            context.window().refreshDiffTabTitle(this);
        }
    }

    private void reportRefreshError(String message) {
        String text = message == null || message.isBlank() ? "Refresh failed" : message;
        if (context.window() != null) {
            context.window().setStatusMessage("Diff refresh failed: " + text);
            context.window().offerDiffConfigureAfterError(this, text);
        }
    }
}
