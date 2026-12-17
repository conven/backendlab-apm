package sample.service;

import org.apache.ibatis.session.SqlSession;

import java.util.List;
import java.util.Map;

/** 어노테이션 없는 레거시 스타일 DAO. 흐름에 보이려면 packages 설정이 필요하다. */
public class ItemDao {
    private final SqlSession session;

    public ItemDao(SqlSession session) {
        this.session = session;
    }

    public List<Map<String, Object>> selectItemList() {
        return session.selectList("sample.ItemMapper.findAll");
    }

    public Map<String, Object> selectItem(Object id) {
        return session.selectOne("sample.ItemMapper.findById", id);
    }

    public int selectSlowReport(int ms) {
        Object v = session.selectOne("sample.ItemMapper.slowReport", ms);
        return v instanceof Number ? ((Number) v).intValue() : 0;
    }

    public void updateTouch(int id) {
        session.update("sample.ItemMapper.touch", id);
    }

    public List<Map<String, Object>> selectBroken() {
        return session.selectList("sample.ItemMapper.broken");
    }
}
