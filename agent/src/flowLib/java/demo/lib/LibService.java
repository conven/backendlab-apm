package demo.lib;

import org.springframework.stereotype.Service;

/** jar 로 묶여 클래스패스에 올라가는 라이브러리 빈. 흐름에 나오면 안 된다 */
@Service
public class LibService {
    public String help(String s) {
        return "[" + new demo.lib.extra.LibTool().wrap(s) + "]";
    }
}
