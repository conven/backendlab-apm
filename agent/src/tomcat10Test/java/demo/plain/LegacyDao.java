package demo.plain;

/** 어노테이션 없는 클래스(XML 빈 등): packages 설정으로만 흐름에 들어간다 */
public class LegacyDao {
    public String load() {
        return new ItemDto().label();
    }
}
