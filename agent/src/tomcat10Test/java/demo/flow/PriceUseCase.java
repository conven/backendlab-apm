package demo.flow;

@UseCase
public class PriceUseCase {
    public int price(String name) {
        return name == null ? 0 : name.length() * 100;
    }
}
