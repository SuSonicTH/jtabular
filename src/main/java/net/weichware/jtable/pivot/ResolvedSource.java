package net.weichware.jtable.pivot;

import net.weichware.jtable.model.ColumnMeta;
import net.weichware.jtable.model.TableMeta;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;
import net.weichware.jtable.views.ViewDefinition;
import net.weichware.jtable.views.ViewValidator;

/** Resolved pivot input: the base table or a saved view's validated SQL and output columns. */
public record ResolvedSource(TableRef table, String viewName, TableMeta meta, String viewSql) {

    public boolean usesView() {
        return viewName != null;
    }

    public String displayName() {
        return viewName == null ? table.displayName() : table.displayName() + " / " + viewName;
    }

    public static ResolvedSource resolve(Workspace workspace, TableRef table, String viewName) {
        if (table == null) {
            throw new StorageException("Pivot table is required");
        }
        return workspace.withConnection(connection -> resolve(connection, workspace, table, viewName));
    }

    public static ResolvedSource resolve(java.sql.Connection connection, Workspace workspace, TableRef table,
                                         String viewName) {
        try {
            if (viewName == null || viewName.isBlank()) {
                TableMeta meta = net.weichware.jtable.model.SchemaIntrospector.loadTable(connection, table);
                return new ResolvedSource(table, null, meta, null);
            }
            ViewDefinition view = net.weichware.jtable.views.ViewRepository.find(connection, table, viewName);
            if (view == null) {
                throw new StorageException("Saved view \"" + viewName + "\" no longer exists for "
                        + table.displayName());
            }
            ViewValidator.ValidationResult validation = ViewValidator.validate(connection, view.sqlText());
            if (!validation.valid()) {
                throw new StorageException("Saved view \"" + viewName + "\" is invalid: "
                        + validation.errorMessage());
            }
            java.util.List<ColumnMeta> columns = validation.meta().columns();
            TableMeta meta = new TableMeta(table, columns);
            return new ResolvedSource(table, viewName, meta, validation.normalizedSql());
        } catch (StorageException e) {
            throw e;
        } catch (java.sql.SQLException e) {
            throw new StorageException("Could not resolve pivot source: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new StorageException("Could not resolve pivot source: " + e.getMessage(), e);
        }
    }
}
