package sample.service;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.util.List;
import java.util.Map;

/** 어노테이션 없는 레거시 스타일 서비스 */
public class ItemService {
    private static final Logger LOG = LogManager.getLogger(ItemService.class);
    private final ItemDao dao;

    public ItemService(ItemDao dao) {
        this.dao = dao;
    }

    public int itemList() {
        List<Map<String, Object>> items = dao.selectItemList();
        LOG.info("items loaded: {}", items.size());
        return items.size();
    }

    public int itemDetails() {
        List<Map<String, Object>> items = dao.selectItemList();
        for (Map<String, Object> it : items) {
            dao.selectItem(it.get("ID")); // 한 건씩 다시 조회 (N+1)
        }
        dao.updateTouch(1);
        LOG.info("detail loaded one by one: {}", items.size());
        return items.size();
    }

    public int report(int ms) {
        dao.selectItemList();
        int v = dao.selectSlowReport(ms);
        LOG.info("report done");
        return v;
    }

    public void broken() {
        dao.selectBroken();
    }
}
