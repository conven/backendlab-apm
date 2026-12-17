package sample.boot;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Map;

@Repository
public class ItemRepository {
    private final JdbcTemplate jdbc;

    public ItemRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public List<Map<String, Object>> findAll() {
        return jdbc.queryForList("SELECT id, name, price FROM item ORDER BY id");
    }

    public List<Integer> findIds() {
        return jdbc.queryForList("SELECT id FROM item", Integer.class);
    }

    public Map<String, Object> findById(int id) {
        return jdbc.queryForMap("SELECT id, name, price FROM item WHERE id = ?", id);
    }

    public int count() {
        Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM item", Integer.class);
        return n == null ? 0 : n;
    }

    public void touchAll() {
        jdbc.update("UPDATE item SET price = price");
    }
}
