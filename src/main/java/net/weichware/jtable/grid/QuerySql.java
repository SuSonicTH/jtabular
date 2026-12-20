package net.weichware.jtable.grid;

public record QuerySql(String sql, java.util.List<Object> params) {

    public QuerySql {
        params = params == null ? java.util.List.of() : java.util.List.copyOf(params);
    }
}
