package net.weichware.jtable.views;

import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** High-level transactional view metadata operations with SQL validation and reconciliation. */
public final class ViewService {

    public record SaveResult(ViewDefinition view, ViewValidator.ValidationResult validation,
                             ViewMetadata.ReconcileResult reconciliation) {
    }

    public static final class ViewException extends RuntimeException {
        public ViewException(String message) {
            super(message);
        }

        public ViewException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private ViewService() {
    }

    public static SaveResult saveView(Workspace workspace, ViewDefinition view, List<String> oldColumnLabels) {
        return saveInternal(workspace, view, oldColumnLabels, false);
    }

    public static SaveResult createView(Workspace workspace, ViewDefinition view) {
        return saveInternal(workspace, view, null, true);
    }

    public static SaveResult updateView(Workspace workspace, ViewDefinition view, List<String> oldColumnLabels) {
        return saveInternal(workspace, view, oldColumnLabels, false);
    }

    private static SaveResult saveInternal(Workspace workspace, ViewDefinition input, List<String> oldColumnLabels,
                                           boolean requireNew) {
        if (input == null || input.table() == null) {
            throw new ViewException("View table is required");
        }
        String name = input.name() == null ? "" : input.name().trim();
        String nameError = ViewDefinition.validateName(name);
        if (nameError != null) {
            throw new ViewException(nameError);
        }
        String sourceMode = input.isBuilderMode() ? ViewDefinition.MODE_BUILDER : ViewDefinition.MODE_SQL;
        String builderJson = null;
        String sqlText;
        if (ViewDefinition.MODE_BUILDER.equals(sourceMode)) {
            ViewBuilderSpec spec;
            try {
                spec = ViewBuilderSql.fromJson(input.builderJson());
                sqlText = ViewBuilderSql.generateSql(input.table(), spec);
                builderJson = ViewBuilderSql.toJson(spec);
            } catch (IllegalArgumentException e) {
                throw new ViewException(e.getMessage(), e);
            }
        } else {
            sqlText = input.sqlText() == null ? "" : input.sqlText().trim();
        }
        ViewValidator.ValidationResult validation = ViewValidator.validate(workspace, sqlText);
        if (!validation.valid()) {
            throw new ViewException(validation.errorMessage());
        }
        ViewDefinition normalized = new ViewDefinition(input.table(), name, sqlText, sourceMode, builderJson,
                input.isDefault());
        SaveResult[] holder = new SaveResult[1];
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                ViewDefinition existing = ViewRepository.find(connection, normalized.table(), normalized.name());
                if (requireNew && existing != null) {
                    throw new ViewException("A view named \"" + normalized.name() + "\" already exists for this table");
                }
                ViewMetadata.ReconcileResult reconcile = new ViewMetadata.ReconcileResult(
                        List.of(), List.of(), List.of(), false);
                if (existing != null) {
                    List<String> oldLabels = oldColumnLabels;
                    if (oldLabels == null) {
                        ViewValidator.ValidationResult oldValidation = ViewValidator.validate(connection,
                                existing.sqlText());
                        if (oldValidation.valid()) {
                            oldLabels = oldValidation.labels();
                        } else {
                            oldLabels = ViewMetadata.storedColumnLabels(connection, normalized.table(),
                                    normalized.name());
                        }
                    }
                    reconcile = ViewMetadata.reconcile(connection, normalized.table(), normalized.name(),
                            oldLabels, validation.labels());
                }
                ViewRepository.save(connection, normalized);
                connection.commit();
                holder[0] = new SaveResult(normalized, validation, reconcile);
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                if (e instanceof ViewException ve) {
                    throw ve;
                }
                throw new ViewException("Could not save view \"" + normalized.name() + "\": " + e.getMessage(), e);
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        workspace.markDirty();
        return holder[0];
    }

    public static void deleteView(Workspace workspace, TableRef table, String viewName) {
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                ViewRepository.delete(connection, table, viewName);
                ViewMetadata.deleteViewMetadata(connection, table, viewName);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                throw e;
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        workspace.markDirty();
    }

    public static void setDefaultView(Workspace workspace, TableRef table, String viewName) {
        workspace.withConnection(connection -> {
            ViewRepository.setDefault(connection, table, viewName);
            return null;
        });
        workspace.markDirty();
    }

    public static void clearDefaultView(Workspace workspace, TableRef table) {
        workspace.withConnection(connection -> {
            ViewRepository.clearDefault(connection, table);
            return null;
        });
        workspace.markDirty();
    }

    /** Duplicates a view under the next available "copy" name including its display/style metadata. */
    public static ViewDefinition duplicateView(Workspace workspace, TableRef table, String sourceName) {
        ViewDefinition[] holder = new ViewDefinition[1];
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                ViewDefinition source = ViewRepository.find(connection, table, sourceName);
                if (source == null) {
                    throw new ViewException("View \"" + sourceName + "\" does not exist");
                }
                String copyName = ViewRepository.uniqueCopyName(connection, table, sourceName);
                ViewDefinition copy = new ViewDefinition(table, copyName, source.sqlText(), source.sourceMode(),
                        source.builderJson(), false);
                ViewRepository.save(connection, copy);
                ViewRepository.copyViewMetadata(connection, table, sourceName, copyName);
                connection.commit();
                holder[0] = copy;
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                if (e instanceof ViewException ve) {
                    throw ve;
                }
                throw new ViewException("Could not duplicate view \"" + sourceName + "\": " + e.getMessage(), e);
            } finally {
                try {
                    connection.setAutoCommit(autoCommit);
                } catch (SQLException ignored) {
                    // best effort
                }
            }
            return null;
        });
        workspace.markDirty();
        return holder[0];
    }

    public static ViewDefinition requireView(Workspace workspace, TableRef table, String name) {
        ViewDefinition view = workspace.findView(table, name);
        if (view == null) {
            throw new ViewException("View \"" + name + "\" does not exist");
        }
        return view;
    }

    /** Ensures a workspace failure is wrapped consistently for UI callers. */
    public static String messageOf(Throwable error) {
        if (error instanceof ViewException) {
            return error.getMessage();
        }
        if (error instanceof StorageException && error.getMessage() != null) {
            return error.getMessage();
        }
        return error == null ? "Unknown error" : (error.getMessage() == null ? error.toString() : error.getMessage());
    }
}
