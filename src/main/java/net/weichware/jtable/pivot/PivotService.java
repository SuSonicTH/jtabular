package net.weichware.jtable.pivot;

import net.weichware.jtable.config.DisplayFormats;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.FileSettings;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/** Transactional pivot operations with validation and display-metadata reconciliation. */
public final class PivotService {

    public record SaveResult(PivotDefinition pivot, ResolvedSource source,
                             PivotMetadata.ReconcileResult reconciliation) {
    }

    public static final class PivotException extends RuntimeException {
        public PivotException(String message) {
            super(message);
        }

        public PivotException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    private PivotService() {
    }

    public static List<PivotDefinition> list(Workspace workspace, TableRef table) {
        return workspace.withConnection(connection -> PivotRepository.list(connection, table));
    }

    public static Map<TableRef, List<PivotDefinition>> listByTable(Workspace workspace) {
        return workspace.withConnection(PivotRepository::listByTable);
    }

    public static PivotDefinition find(Workspace workspace, TableRef table, String pivotName) {
        return workspace.withConnection(connection -> PivotRepository.find(connection, table, pivotName));
    }

    public static SaveResult create(Workspace workspace, PivotDefinition pivot, List<String> columnKeys) {
        return saveInternal(workspace, pivot, List.of(), columnKeys, true);
    }

    public static SaveResult update(Workspace workspace, PivotDefinition pivot, List<String> oldColumnKeys,
                                    List<String> columnKeys) {
        return saveInternal(workspace, pivot, oldColumnKeys, columnKeys, false);
    }

    private static SaveResult saveInternal(Workspace workspace, PivotDefinition input,
                                           List<String> oldColumnKeys, List<String> newColumnKeys,
                                           boolean requireNew) {
        if (input == null || input.table() == null) {
            throw new PivotException("Pivot table is required");
        }
        String nameError = PivotDefinition.validateName(input.name());
        if (nameError != null) {
            throw new PivotException(nameError);
        }
        PivotDefinition normalized = new PivotDefinition(input.table(), input.name().trim(),
                input.sourceView(), input.spec());
        SaveResult[] holder = new SaveResult[1];
        try {
            workspace.withConnection(connection -> {
                boolean autoCommit = connection.getAutoCommit();
                connection.setAutoCommit(false);
                try {
                    PivotDefinition existing = PivotRepository.find(connection, normalized.table(),
                            normalized.name());
                    if (requireNew && existing != null) {
                        throw new PivotException("A pivot named \"" + normalized.name()
                                + "\" already exists for this table");
                    }
                    if (!requireNew && existing == null) {
                        throw new PivotException("Pivot \"" + normalized.name() + "\" no longer exists");
                    }
                    ResolvedSource source;
                    try {
                        source = ResolvedSource.resolve(connection, workspace, normalized.table(),
                                normalized.sourceView());
                    } catch (RuntimeException e) {
                        throw new PivotException(messageOf(e), e);
                    }
                    DisplayFormats formats;
                    try {
                        formats = FileSettings.loadFormats(connection);
                    } catch (SQLException e) {
                        formats = DisplayFormats.defaults();
                    }
                    PivotValidator.ValidationResult validation = PivotValidator.validate(connection, source,
                            normalized.spec(), formats, workspace);
                    if (!validation.valid()) {
                        throw new PivotException(validation.errorMessage());
                    }
                    PivotRepository.save(connection, normalized);
                    PivotMetadata.ReconcileResult reconcile = PivotMetadata.reconcile(connection,
                            normalized.table(), normalized.name(), oldColumnKeys, newColumnKeys);
                    connection.commit();
                    holder[0] = new SaveResult(normalized, source, reconcile);
                } catch (SQLException | RuntimeException e) {
                    try {
                        connection.rollback();
                    } catch (SQLException rollbackFailure) {
                        e.addSuppressed(rollbackFailure);
                    }
                    if (e instanceof PivotException pe) {
                        throw pe;
                    }
                    throw new PivotException("Could not save pivot \"" + normalized.name() + "\": "
                            + messageOf(e), e);
                } finally {
                    try {
                        connection.setAutoCommit(autoCommit);
                    } catch (SQLException ignored) {
                        // best effort
                    }
                }
                return null;
            });
        } catch (PivotException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new PivotException(messageOf(e), e);
        }
        workspace.markDirty();
        return holder[0];
    }

    /**
     * Re-points a saved pivot at another table/view source without validating the existing
     * field layout against it. Used to repair a broken pivot after its source view changed or
     * was removed: refreshing the tab validates the layout and lets the user fix missing fields.
     */
    public static PivotDefinition repairSource(Workspace workspace, TableRef table, String pivotName,
                                               String newSourceView) {
        PivotDefinition[] holder = new PivotDefinition[1];
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                PivotDefinition existing = PivotRepository.find(connection, table, pivotName);
                if (existing == null) {
                    throw new PivotException("Pivot \"" + pivotName + "\" no longer exists");
                }
                try {
                    ResolvedSource.resolve(connection, workspace, table, newSourceView);
                } catch (RuntimeException e) {
                    throw new PivotException(messageOf(e), e);
                }
                PivotDefinition updated = existing.withSourceView(newSourceView);
                PivotRepository.save(connection, updated);
                connection.commit();
                holder[0] = updated;
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                if (e instanceof PivotException pe) {
                    throw pe;
                }
                throw new PivotException("Could not change pivot source: " + messageOf(e), e);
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

    public static void delete(Workspace workspace, TableRef table, String pivotName) {
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                if (PivotRepository.find(connection, table, pivotName) == null) {
                    throw new PivotException("Pivot \"" + pivotName + "\" no longer exists");
                }
                PivotRepository.delete(connection, table, pivotName);
                PivotMetadata.deletePivotMetadata(connection, table, pivotName);
                connection.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                if (e instanceof PivotException pe) {
                    throw pe;
                }
                throw new PivotException("Could not delete pivot \"" + pivotName + "\": " + messageOf(e), e);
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

    public static PivotDefinition rename(Workspace workspace, TableRef table, String oldName, String newName) {
        String trimmed = newName == null ? "" : newName.trim();
        String nameError = PivotDefinition.validateName(trimmed);
        if (nameError != null) {
            throw new PivotException(nameError);
        }
        if (trimmed.equals(oldName)) {
            PivotDefinition existing = find(workspace, table, oldName);
            if (existing == null) {
                throw new PivotException("Pivot \"" + oldName + "\" no longer exists");
            }
            return existing;
        }
        PivotDefinition[] holder = new PivotDefinition[1];
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                PivotDefinition existing = PivotRepository.find(connection, table, oldName);
                if (existing == null) {
                    throw new PivotException("Pivot \"" + oldName + "\" no longer exists");
                }
                if (PivotRepository.exists(connection, table, trimmed)) {
                    throw new PivotException("A pivot named \"" + trimmed + "\" already exists for this table");
                }
                PivotRepository.rename(connection, table, oldName, trimmed);
                PivotMetadata.rekey(connection, table, oldName, trimmed);
                connection.commit();
                holder[0] = existing.withName(trimmed);
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                if (e instanceof PivotException pe) {
                    throw pe;
                }
                throw new PivotException("Could not rename pivot \"" + oldName + "\": " + messageOf(e), e);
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

    public static PivotDefinition duplicate(Workspace workspace, TableRef table, String sourceName) {
        PivotDefinition[] holder = new PivotDefinition[1];
        workspace.withConnection(connection -> {
            boolean autoCommit = connection.getAutoCommit();
            connection.setAutoCommit(false);
            try {
                PivotDefinition source = PivotRepository.find(connection, table, sourceName);
                if (source == null) {
                    throw new PivotException("Pivot \"" + sourceName + "\" no longer exists");
                }
                String targetName = PivotRepository.uniqueCopyName(connection, table, sourceName);
                ResolvedSource resolved = ResolvedSource.resolve(connection, workspace, table, source.sourceView());
                DisplayFormats formats;
                try {
                    formats = FileSettings.loadFormats(connection);
                } catch (SQLException e) {
                    formats = DisplayFormats.defaults();
                }
                PivotValidator.ValidationResult validation = PivotValidator.validate(connection, resolved,
                        source.spec(), formats, workspace);
                if (!validation.valid()) {
                    throw new PivotException("Cannot duplicate broken pivot \"" + sourceName + "\": "
                            + validation.errorMessage());
                }
                PivotDefinition copy = new PivotDefinition(table, targetName, source.sourceView(), source.spec());
                PivotRepository.save(connection, copy);
                PivotMetadata.copy(connection, table, sourceName, targetName);
                connection.commit();
                holder[0] = copy;
            } catch (SQLException | RuntimeException e) {
                try {
                    connection.rollback();
                } catch (SQLException rollbackFailure) {
                    e.addSuppressed(rollbackFailure);
                }
                if (e instanceof PivotException pe) {
                    throw pe;
                }
                throw new PivotException("Could not duplicate pivot \"" + sourceName + "\": "
                        + messageOf(e), e);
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

    private static String messageOf(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank() ? error.getClass().getSimpleName() : message;
    }
}
