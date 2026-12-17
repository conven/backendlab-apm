package demo.hotswap;

/** 핫스왑 테스트용 자식 JVM. 디버거가 Greeter 를 바꾸면 출력이 v1 에서 v2 로 바뀐다. */
public final class Main {
    private Main() {
    }

    public static void main(String[] args) throws Exception {
        Ticker ticker = new Ticker();
        for (int i = 0; i < 600; i++) {
            System.out.println("greet=" + ticker.tick());
            System.out.flush();
            Thread.sleep(100);
        }
    }
}
