package net.weichware.jtable.diff;

import net.weichware.jtable.TestSupport;
import net.weichware.jtable.config.ConfigLocator;
import net.weichware.jtable.config.SettingsStore;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.Workspace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DiffControllerTest {

    private static DiffSetupController.AsyncRunner synchronousRunner() {
        return (label, cancel, task, progress, onSuccess, onError) -> {
            try {
                Object result = task.run(cancel, progress);
                onSuccess.accept(result);
            } catch (Throwable e) {
                onError.accept(e);
            }
            return () -> cancel.cancel();
        };
    }

    private static final class RecordingListener implements DiffSetupController.Listener {
        final List<String> errors = new ArrayList<>();
        final List<DiffKeyProblem> keyProblems = new ArrayList<>();
        final List<DiffResultSession> results = new ArrayList<>();
        int stateChanges;
        int cancellations;

        @Override
        public void onStateChanged() {
            stateChanges++;
        }

        @Override
        public void onKeyProblem(DiffKeyProblem problem) {
            keyProblems.add(problem);
        }

        @Override
        public void onResultReady(DiffResultSession result) {
            results.add(result);
        }

        @Override
        public void onError(String message) {
            errors.add(message);
        }

        @Override
        public void onCancelled() {
            cancellations++;
        }
    }

    private static void createTables(Workspace ws) {
        ws.withConnection(c -> {
            try (Statement st = c.createStatement()) {
                st.execute("CREATE TABLE A(ID INT PRIMARY KEY, NAME VARCHAR(20), OLD VARCHAR(10))");
                st.execute("CREATE TABLE B(ID INT PRIMARY KEY, NAME VARCHAR(20))");
                st.execute("CREATE TABLE C(ID INT PRIMARY KEY, NAME VARCHAR(20))");
                st.execute("CREATE TABLE DUP(ID INT, NAME VARCHAR(20))");
                st.execute("INSERT INTO DUP VALUES (1,'a'),(1,'b')");
                st.execute("CREATE TABLE DUPB(ID INT, NAME VARCHAR(20))");
                st.execute("INSERT INTO DUPB VALUES (1,'a'),(1,'c'),(1,'d')");
            }
            return null;
        });
    }

    @Test
    void draftSaveModifiedSaveAsAndTableAChangeStateMachine(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            DiffSetupController controller = new DiffSetupController(ws, store, synchronousRunner());
            RecordingListener listener = new RecordingListener();
            controller.setListener(listener);
            controller.startNew(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")));
            assertThat(controller.isDraft()).isTrue();
            assertThat(controller.isModified()).isFalse();
            assertThat(controller.config().rules()).hasSize(3);
            assertThat(controller.config().rules().stream().filter(DiffColumnRule::key))
                    .extracting(DiffColumnRule::columnA).containsExactly("ID");

            // A draft needs a valid name for Save.
            assertThat(controller.canSave()).isFalse();
            controller.setDefinitionName("My Diff");
            assertThat(controller.canSave()).isTrue();
            assertThat(controller.saveCurrent(false)).isTrue();
            assertThat(controller.isDraft()).isFalse();
            assertThat(controller.isModified()).isFalse();
            assertThat(DiffDefinitionRepository.find(ws, new TableRef("PUBLIC", "A"), "My Diff")).isNotNull();

            // Changing a rule marks loaded definition modified; Save updates it.
            controller.setUnimportant(1, true);
            assertThat(controller.isModified()).isTrue();
            assertThat(controller.title()).contains("*");
            assertThat(controller.canSave()).isTrue();
            assertThat(controller.saveCurrent(false)).isTrue();
            assertThat(controller.isModified()).isFalse();
            assertThat(DiffDefinitionRepository.find(ws, new TableRef("PUBLIC", "A"), "My Diff")
                    .config().rules().get(1).unimportant()).isTrue();

            // Collision overwrite flow for Save As.
            DiffDefinition existing = new DiffDefinition(new TableRef("PUBLIC", "A"), "Other",
                    controller.config());
            DiffDefinitionRepository.save(ws, existing);
            assertThatThrownBy(() -> controller.saveAs("other", false))
                    .isInstanceOf(DiffSetupController.RequiresOverwriteException.class);
            assertThat(controller.saveAs("other", true)).isTrue();
            assertThat(controller.loadedName()).isEqualTo("Other");

            // Changing Table A disables Save and requires Save As.
            controller.setSources(DiffSource.table(new TableRef("PUBLIC", "C")),
                    DiffSource.table(new TableRef("PUBLIC", "B")));
            assertThat(controller.loadedTableAChanged()).isTrue();
            assertThat(controller.canSave()).isFalse();
            controller.setDefinitionName("C vs B");
            assertThat(controller.canSaveAs()).isTrue();
            assertThat(controller.saveAs("C vs B", false)).isTrue();
            assertThat(controller.loadedTableA()).isEqualTo(new TableRef("PUBLIC", "C"));
            assertThat(DiffDefinitionRepository.find(ws, new TableRef("PUBLIC", "C"), "C vs B")).isNotNull();

            // Rename loaded definition and delete turns it into a draft keeping config.
            assertThat(controller.renameLoadedDefinition("C vs B Renamed")).isTrue();
            assertThat(DiffDefinitionRepository.find(ws, new TableRef("PUBLIC", "C"), "C vs B")).isNull();
            assertThat(DiffDefinitionRepository.find(ws, new TableRef("PUBLIC", "C"), "C vs B Renamed")).isNotNull();
            DiffConfig beforeDelete = controller.config();
            assertThat(controller.deleteLoadedDefinition()).isTrue();
            assertThat(controller.isDraft()).isTrue();
            assertThat(controller.isModified()).isFalse();
            assertThat(controller.config()).isSameAs(beforeDelete);
            controller.close();
        }
    }

    @Test
    void loadingSavedDefinitionRetainsMissingRulesAndAppendsNewColumns(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            DiffConfig savedConfig = new DiffConfig(
                    DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")),
                    List.of(DiffColumnRule.mapped("ID", "ID").withKey(true),
                            DiffColumnRule.mapped("NAME", "NAME"),
                            DiffColumnRule.unmatchedA("GONE")),
                    DiffKeyResolution.REQUIRE_UNIQUE, DiffConfig.CURRENT_VERSION);
            DiffDefinition definition = new DiffDefinition(new TableRef("PUBLIC", "A"), "Saved", savedConfig);
            DiffDefinitionRepository.save(ws, definition);
            DiffSetupController controller = new DiffSetupController(ws, store, synchronousRunner());
            controller.loadDefinition(definition);
            assertThat(controller.config().rules()).extracting(DiffColumnRule::columnA, DiffColumnRule::columnB)
                    .containsExactly(
                            org.assertj.core.groups.Tuple.tuple("ID", "ID"),
                            org.assertj.core.groups.Tuple.tuple("NAME", "NAME"),
                            org.assertj.core.groups.Tuple.tuple("GONE", null),
                            org.assertj.core.groups.Tuple.tuple("OLD", null));
            List<String> unresolved = controller.unresolvedDescriptions();
            assertThat(unresolved).anyMatch(u -> u.contains("GONE"));
            assertThat(controller.isResolved()).isFalse();
            assertThat(controller.canCompare()).isFalse();
            assertThat(controller.validate()).contains("Unresolved");
            assertThat(controller.config().rules()).filteredOn(DiffColumnRule::newColumn)
                    .extracting(DiffColumnRule::columnA).contains("OLD");
            // Remove missing rule -> resolved and compare works.
            int goneIndex = -1;
            for (int i = 0; i < controller.config().rules().size(); i++) {
                if ("GONE".equals(controller.config().rules().get(i).columnA())) {
                    goneIndex = i;
                }
            }
            assertThat(goneIndex).isGreaterThanOrEqualTo(0);
            controller.removeRule(goneIndex);
            assertThat(controller.isResolved()).isTrue();
            assertThat(controller.validate()).isNull();
            assertThat(controller.isModified()).isTrue();
            controller.close();
        }
    }

    @Test
    void ruleFlagInteractionsAndToleranceValidation(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            DiffSetupController controller = new DiffSetupController(ws, store, synchronousRunner());
            controller.startNew(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "C")));
            // Rule 1 is NAME -> NAME.
            controller.setUnimportant(1, true);
            assertThat(controller.config().rules().get(1).unimportant()).isTrue();
            assertThat(controller.config().rules().get(1).ignored()).isFalse();
            controller.setIgnored(1, true);
            assertThat(controller.config().rules().get(1).ignored()).isTrue();
            assertThat(controller.config().rules().get(1).unimportant()).isFalse();
            assertThat(controller.config().rules().get(1).key()).isFalse();
            controller.setIgnored(1, false);
            controller.setKey(1, true);
            assertThat(controller.config().rules().get(1).key()).isTrue();
            assertThat(controller.config().rules().get(1).ignored()).isFalse();
            controller.setMode(1, DiffMatchMode.NUMERIC_TOLERANCE);
            assertThat(controller.config().rules().get(1).key()).isFalse();
            controller.setAbsoluteTolerance(1, new BigDecimal("0.5"));
            assertThat(controller.config().rules().get(1).effectiveAbsoluteTolerance())
                    .isEqualByComparingTo("0.5");
            assertThatThrownBy(() -> controller.setAbsoluteTolerance(1, new BigDecimal("-1")))
                    .isInstanceOf(IllegalArgumentException.class);
            controller.setMode(1, DiffMatchMode.TRIM);
            assertThat(controller.config().rules().get(1).effectiveAbsoluteTolerance())
                    .isEqualByComparingTo("0");
            assertThatThrownBy(() -> controller.setRelativeTolerance(1, new BigDecimal("1")))
                    .isInstanceOf(IllegalArgumentException.class);
            controller.setKey(1, true);
            assertThat(controller.config().rules().get(1).key()).isTrue();
            controller.setMode(1, DiffMatchMode.EXACT);
            controller.setBlankEqualsNull(1, true);
            assertThat(controller.config().rules().get(1).blankEqualsNull()).isFalse();
            controller.setMode(1, DiffMatchMode.CASE_INSENSITIVE);
            controller.setBlankEqualsNull(1, true);
            assertThat(controller.config().rules().get(1).blankEqualsNull()).isTrue();
            controller.close();
        }
    }

    @Test
    void keyFallbackDuplicatePairingAndAllComparedDisabledWithoutImportantPair(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            DiffSetupController controller = new DiffSetupController(ws, store, synchronousRunner());
            RecordingListener listener = new RecordingListener();
            controller.setListener(listener);
            controller.startNew(DiffSource.table(new TableRef("PUBLIC", "DUP")),
                    DiffSource.table(new TableRef("PUBLIC", "DUPB")));
            // No PK => no keys preselected.
            assertThat(controller.config().rules().stream().noneMatch(DiffColumnRule::key)).isTrue();
            controller.setKey(0, true);
            controller.startCompare();
            assertThat(controller.keyProblem()).isNotNull();
            assertThat(controller.keyProblem().kind()).isEqualTo(DiffKeyProblem.Kind.DUPLICATE_KEY);
            assertThat(listener.keyProblems).isNotEmpty();
            assertThat(listener.results).isEmpty();
            // Pair duplicates by order resolves key problem and completes.
            controller.pairDuplicatesByOrder();
            assertThat(listener.errors).isEmpty();
            assertThat(listener.results).hasSize(1);
            DiffResultSession result = listener.results.get(0);
            assertThat(result.summary().equal()).isEqualTo(1);
            assertThat(result.summary().changed()).isEqualTo(1);
            assertThat(result.summary().added()).isEqualTo(1);
            result.dispose();
            controller.close();

            // No important mapped pair => ALL_COMPARED option unavailable.
            DiffSetupController controller2 = new DiffSetupController(ws, store, synchronousRunner());
            controller2.startNew(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")));
            for (int i = 0; i < controller2.config().rules().size(); i++) {
                controller2.setUnimportant(i, true);
            }
            assertThat(controller2.canUseAllComparedColumns()).isFalse();
            controller2.setUnimportant(0, false);
            assertThat(controller2.canUseAllComparedColumns()).isTrue();
            controller2.close();
        }
    }

    @Test
    void presetsExplicitApplyWarningsAndOverwrite(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            DiffSetupController controller = new DiffSetupController(ws, store, synchronousRunner());
            controller.startNew(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")));
            controller.setUnimportant(1, true);
            assertThat(controller.savePreset("P1", false)).isTrue();
            assertThat(controller.listPresets()).extracting(DiffPreset::name).contains("P1");
            // Preset never applies implicitly when listing/finding.
            controller.startNew(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")));
            assertThat(controller.config().rules().get(1).unimportant()).isFalse();
            DiffSetupController.ApplyOutcome applied = controller.applyPreset("p1");
            assertThat(applied.applied()).isTrue();
            assertThat(applied.warnings()).isEmpty();
            assertThat(controller.config().rules().get(1).unimportant()).isTrue();
            assertThat(controller.config().rules().get(0).key()).isTrue();
            // Overwrite requires flag.
            assertThatThrownBy(() -> controller.savePreset("P1", false))
                    .isInstanceOf(DiffSetupController.RequiresOverwriteException.class);
            assertThat(controller.savePreset("P1", true)).isTrue();
            controller.deletePreset("P1");
            assertThat(controller.listPresets()).isEmpty();
            controller.close();
        }
    }

    @Test
    void completeFailureAndKeyCancelClosePreparedAndDefinitionEventsFire(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            java.util.concurrent.atomic.AtomicReference<PreparedDiff> staged = new java.util.concurrent.atomic.AtomicReference<>();
            java.util.concurrent.atomic.AtomicInteger submits = new java.util.concurrent.atomic.AtomicInteger();
            DiffSetupController.AsyncRunner runner = (label, cancel, task, progress, onSuccess, onError) -> {
                if (label.startsWith("Comparing rows")) {
                    onError.accept(new RuntimeException("complete failed"));
                    return () -> cancel.cancel();
                }
                try {
                    Object r;
                    if (label.startsWith("Preparing")) {
                        r = task.run(cancel, progress);
                        staged.set((PreparedDiff) r);
                    } else {
                        r = task.run(cancel, progress);
                    }
                    onSuccess.accept(r);
                } catch (Throwable e) {
                    onError.accept(e);
                }
                return () -> cancel.cancel();
            };
            DiffSetupController controller = new DiffSetupController(ws, store, runner);
            RecordingListener listener = new RecordingListener();
            controller.setListener(listener);
            controller.startNew(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")));
            controller.startCompare();
            assertThat(listener.errors).anyMatch(e -> e.contains("complete failed"));
            assertThat(staged.get()).isNotNull();
            assertThat(staged.get().isClosed()).isTrue();

            // Cancel key prompt closes the staged prepared diff and clears problem.
            DiffSetupController keyController = new DiffSetupController(ws, store, synchronousRunner());
            RecordingListener keyListener = new RecordingListener();
            keyController.setListener(keyListener);
            keyController.startNew(DiffSource.table(new TableRef("PUBLIC", "DUP")),
                    DiffSource.table(new TableRef("PUBLIC", "DUPB")));
            keyController.setKey(0, true);
            keyController.startCompare();
            PreparedDiff pending = keyController.prepared();
            assertThat(pending).isNotNull();
            assertThat(keyController.keyProblem()).isNotNull();
            keyController.cancelKeyPrompt();
            assertThat(keyController.prepared()).isNull();
            assertThat(keyController.keyProblem()).isNull();
            assertThat(pending.isClosed()).isTrue();
            keyController.close();

            // Definition rename/delete events propagate for open tab updates.
            List<String> events = new ArrayList<>();
            DiffSetupController c2 = new DiffSetupController(ws, store, synchronousRunner());
            c2.setListener(new DiffSetupController.Listener() {
                @Override
                public void onDefinitionRenamed(TableRef tableA, String oldName, String newName) {
                    events.add("rename:" + oldName + "->" + newName);
                }

                @Override
                public void onDefinitionDeleted(TableRef tableA, String name) {
                    events.add("delete:" + name);
                }
            });
            c2.startNew(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")));
            c2.setDefinitionName("Def1");
            c2.saveCurrent(false);
            assertThat(c2.renameLoadedDefinition("Def2")).isTrue();
            assertThat(events).containsExactly("rename:Def1->Def2");
            assertThat(c2.deleteLoadedDefinition()).isTrue();
            assertThat(events).containsExactly("rename:Def1->Def2", "delete:Def2");
            // Busy guards reject definition/work supersede operations.
            List<DiffKeyProblem> keyProblems = new ArrayList<>();
            c2.setListener(new DiffSetupController.Listener() {
                @Override
                public void onKeyProblem(DiffKeyProblem p) {
                    keyProblems.add(p);
                }
            });
            c2.setSources(DiffSource.table(new TableRef("PUBLIC", "DUP")),
                    DiffSource.table(new TableRef("PUBLIC", "DUPB")));
            c2.setKey(0, true);
            c2.startCompare();
            assertThat(c2.keyProblem()).isNotNull();
            PreparedDiff oldPrepared = c2.prepared();
            assertThat(oldPrepared).isNotNull();
            // Superseding prepared via source change closes old prepared session.
            c2.setSources(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")));
            assertThat(oldPrepared.isClosed()).isTrue();
            assertThat(keyProblems).isNotEmpty();
            c2.close();
            controller.close();
        }
    }

    @Test
    void unmatchedRulesCanonicalizeInControllerState(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            DiffSetupController controller = new DiffSetupController(ws, store, synchronousRunner());
            controller.startNew(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")));
            int oldIndex = -1;
            for (int i = 0; i < controller.config().rules().size(); i++) {
                if ("OLD".equals(controller.config().rules().get(i).columnA())) {
                    oldIndex = i;
                }
            }
            assertThat(oldIndex).isGreaterThanOrEqualTo(0);
            final int ruleIndex = oldIndex;
            controller.setMode(ruleIndex, DiffMatchMode.NUMERIC_TOLERANCE);
            DiffColumnRule rule = controller.config().rules().get(ruleIndex);
            assertThat(rule.mode()).isEqualTo(DiffMatchMode.EXACT);
            assertThat(rule.effectiveAbsoluteTolerance()).isEqualByComparingTo("0");
            assertThatThrownBy(() -> controller.setAbsoluteTolerance(ruleIndex, new BigDecimal("2")))
                    .isInstanceOf(IllegalArgumentException.class);
            controller.setKey(oldIndex, true);
            assertThat(controller.config().rules().get(oldIndex).key()).isFalse();
            controller.setDefinitionName("Canonical");
            assertThat(controller.saveCurrent(false)).isTrue();
            assertThat(controller.isModified()).isFalse();
            controller.close();
        }
    }


    @Test
    void resultReadyPrecedesStateChangeAndRedefineUsesSpecificCallback(@TempDir Path root) throws Exception {
        ConfigLocator locator = TestSupport.locator(root);
        SettingsStore store = new SettingsStore(locator);
        store.initialize();
        try (store; Workspace ws = Workspace.createInMemory(locator, store)) {
            createTables(ws);
            DiffSetupController controller = new DiffSetupController(ws, store, synchronousRunner());
            List<String> callbacks = new ArrayList<>();
            controller.setListener(new DiffSetupController.Listener() {
                @Override
                public void onStateChanged() {
                    callbacks.add("state");
                }

                @Override
                public void onResultReady(DiffResultSession result) {
                    callbacks.add("result");
                    result.dispose();
                }
            });
            controller.startNew(DiffSource.table(new TableRef("PUBLIC", "A")),
                    DiffSource.table(new TableRef("PUBLIC", "B")));
            callbacks.clear();
            controller.startCompare();
            assertThat(callbacks).contains("result");
            assertThat(callbacks.indexOf("result")).isEqualTo(callbacks.lastIndexOf("state") + 1);

            DiffSetupController keyController = new DiffSetupController(ws, store, synchronousRunner());
            List<String> keyCallbacks = new ArrayList<>();
            keyController.setListener(new DiffSetupController.Listener() {
                @Override
                public void onStateChanged() {
                    keyCallbacks.add("state");
                }

                @Override
                public void onRedefineKeyRequested() {
                    keyCallbacks.add("redefine");
                }

                @Override
                public void onKeyProblem(DiffKeyProblem problem) {
                    keyCallbacks.add("problem");
                }
            });
            keyController.startNew(DiffSource.table(new TableRef("PUBLIC", "DUP")),
                    DiffSource.table(new TableRef("PUBLIC", "DUPB")));
            keyController.setKey(0, true);
            keyController.startCompare();
            assertThat(keyController.keyProblem()).isNotNull();
            keyCallbacks.clear();
            keyController.redefineKeys();
            assertThat(keyCallbacks).containsExactly("redefine");
            keyController.close();
            controller.close();
        }
    }

}
