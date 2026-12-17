package demo.flow;

import org.springframework.stereotype.Repository;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;

@Repository
public class OrderRepository {
    private final DataSource ds;

    public OrderRepository(DataSource ds) {
        this.ds = ds;
    }

    public String findName(int id) {
        try (Connection c = ds.getConnection();
             PreparedStatement p = c.prepareStatement("SELECT name FROM item WHERE id = ?")) {
            p.setInt(1, id);
            try (ResultSet rs = p.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
