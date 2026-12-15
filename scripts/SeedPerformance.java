import org.h2.tools.RunScript;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

public class SeedPerformance {
    public static void main(String[] args) throws Exception {
        int rows = Integer.parseInt(args[0]);
        if (rows < 600_000 || rows > 2_000_000) {
            throw new IllegalArgumentException("Use entre 600000 y 2000000 filas.");
        }
        try (var connection = DriverManager.getConnection("jdbc:h2:file:./.local/performance-bank",
                "sa", System.getenv("DB_PASSWORD"))) {
            for (String script : new String[]{"schema.sql", "data.sql"}) {
                try (var reader = Files.newBufferedReader(Path.of("src", "main", "resources", script))) {
                    RunScript.execute(connection, reader);
                }
            }
            try (var statement = connection.createStatement();
                 var count = statement.executeQuery("SELECT COUNT(*) FROM movements WHERE reference LIKE 'PERF%'")) {
                count.next();
                if (count.getLong(1) != 0) {
                    throw new IllegalStateException("La base de rendimiento ya tiene datos sinteticos; no se sobrescriben.");
                }
            }
            OffsetDateTime end = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1);
            OffsetDateTime start = end.minusMonths(13);
            long seconds = Duration.between(start, end).getSeconds();
            connection.setAutoCommit(false);
            try (var insert = connection.prepareStatement("""
                    INSERT INTO movements(id,account_number,occurred_at,type,amount,reference)
                    SELECT 1000000+X,'20050000418',
                    DATEADD('SECOND',CAST((X-1)*?/? AS BIGINT),CAST(? AS TIMESTAMP WITH TIME ZONE)),
                    'RECAUDO',10000,'PERF'||LPAD(CAST(X AS VARCHAR),12,'0')
                    FROM SYSTEM_RANGE(?,?)
                    """)) {
                for (int first = 1; first <= rows; first += 10_000) {
                    insert.setLong(1, seconds);
                    insert.setInt(2, rows);
                    insert.setObject(3, start);
                    insert.setInt(4, first);
                    insert.setInt(5, Math.min(rows, first + 9_999));
                    insert.executeUpdate();
                    connection.commit();
                }
            }
            try (var statement = connection.createStatement()) {
                statement.execute("ANALYZE");
            }
            System.out.println("Filas sinteticas=" + rows + "; historia=13 meses; base=performance-bank; sin modificar banco.");
        }
    }
}
