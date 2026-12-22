package net.weichware.jtable.views;

import net.weichware.jtable.grid.ResultSource;
import net.weichware.jtable.model.TableRef;
import net.weichware.jtable.query.ResultMaterializer;
import net.weichware.jtable.storage.StorageException;
import net.weichware.jtable.storage.Workspace;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;

/** Executes saved view SQL once and materializes it into a session-local {@link ViewSource}. */
public final class ViewMaterializer {

    private ViewMaterializer() {
    }

    public static ViewSource materialize(Workspace workspace, TableRef table, ViewDefinition definition,
                                         BooleanSupplier cancelled, LongConsumer rowsProgress) {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new ResultMaterializer.CancelledException();
        }
        try {
            return workspace.withConnection(connection -> {
                if (cancelled != null && cancelled.getAsBoolean()) {
                    throw new ResultMaterializer.CancelledException();
                }
                try (Statement statement = connection.createStatement();
                     ResultSet rs = statement.executeQuery(definition.sqlText())) {
                    ResultSource materialized = ResultMaterializer.materialize(workspace, rs, definition.name(),
                            table, definition.sqlText(), cancelled, rowsProgress);
                    return new ViewSource(table, definition, materialized);
                } catch (SQLException e) {
                    throw new StorageException("View \"" + definition.name() + "\" failed: " + e.getMessage(), e);
                }
            });
        } catch (StorageException e) {
            throw e;
        } catch (ResultMaterializer.CancelledException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new StorageException("View \"" + definition.name() + "\" could not be materialized: "
                    + e.getMessage(), e);
        }
    }
}
