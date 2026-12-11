package cl.etimo.conciliumdb.db;

/** A table as the data dictionary names it: its schema and its name, both exactly as stored. */
public record StoredTable(String schema, String name) {}
