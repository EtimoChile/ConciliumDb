/**
 * Thin command-line entry points ({@code cdb-diff}, {@code cdb-sync}, {@code cdb-init}, {@code
 * cdb-crypt}) that delegate to the core and exit with {@code 0} on success, {@code 1} on failure;
 * {@code cdb-diff} exits with {@code 2} when it completes and finds differences.
 */
package cl.etimo.conciliumdb.cli;
