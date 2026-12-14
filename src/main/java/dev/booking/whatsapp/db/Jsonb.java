package dev.booking.whatsapp.db;

import java.sql.SQLException;
import org.postgresql.util.PGobject;

public final class Jsonb {

    private Jsonb() {
    }

    public static PGobject of(String json) {
        try {
            PGobject value = new PGobject();
            value.setType("jsonb");
            value.setValue(json);
            return value;
        } catch (SQLException ex) {
            throw new IllegalStateException("Could not bind jsonb", ex);
        }
    }
}
