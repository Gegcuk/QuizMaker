import org.flywaydb.core.Flyway;

/** Only launched inside an isolated MySQL test namespace with a synthetic identity. */
public final class UpgradeFixture {
    public static void main(String[] args) {
        var flyway = Flyway.configure()
                .dataSource(System.getenv("SPRING_DATASOURCE_URL"),
                        System.getenv("SPRING_DATASOURCE_USERNAME"), System.getenv("SPRING_DATASOURCE_PASSWORD"))
                .locations("filesystem:/fixture/migrations")
                .validateMigrationNaming(true).validateOnMigrate(true).cleanDisabled(true)
                .baselineOnMigrate(false).outOfOrder(false).failOnMissingLocations(true)
                .target(args[1]).load();
        if (args[0].equals("migrate")) {
            flyway.migrate();
        } else if (args[0].equals("validate")) {
            flyway.validate();
            if (flyway.info().pending().length != 0) throw new IllegalStateException("Pending migrations");
        } else {
            throw new IllegalArgumentException("Unknown fixture operation");
        }
    }
}
