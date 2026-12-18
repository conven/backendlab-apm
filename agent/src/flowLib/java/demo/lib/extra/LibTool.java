package demo.lib.extra;

import org.springframework.stereotype.Component;

/** jar 안이지만 사용자가 직접 넣은 패키지(extra)라 흐름에 나와야 한다 */
@Component
public class LibTool {
    public String wrap(String s) {
        return "<" + s + ">";
    }
}
