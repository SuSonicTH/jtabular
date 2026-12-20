package net.weichware.jtable.model;

/** Identity of a physical table: schema plus table name. */
public record TableRef(String schema, String name) {

    public TableRef {
        if (schema == null || schema.isBlank()) {
            throw new IllegalArgumentException("schema must not be blank");
        }
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("table name must not be blank");
        }
    }

    public boolean isPublic() {
        return "PUBLIC".equalsIgnoreCase(schema);
    }

    public String displayName() {
        return isPublic() ? name : schema + "." + name;
    }
}
