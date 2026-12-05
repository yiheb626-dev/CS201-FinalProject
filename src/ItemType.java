/** Fixed report categories. The UI displays the label and the store persists the enum name. */
enum ItemType {
    ELECTRONICS("Electronics"),
    ID_AND_CARDS("IDs & cards"),
    KEYS("Keys"),
    BAGS("Bags & wallets"),
    CLOTHING("Clothing & accessories"),
    BOOKS("Books & stationery"),
    BOTTLES("Bottles & drinkware"),
    UMBRELLAS("Umbrellas"),
    SPORTS("Sports equipment"),
    OTHER("Other");

    private final String label;

    ItemType(String label) { this.label = label; }

    @Override public String toString() { return label; }
}
