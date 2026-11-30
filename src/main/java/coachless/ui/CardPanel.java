package coachless.ui;
 
import coachless.data.CardCatalog;
import coachless.data.SaveFileManager;
import coachless.data.SaveQueries;
 
import java.util.ArrayList;
import java.util.List;
 
public class CardPanel extends TablePanel {
    // Categories the "Remove junk" button hides. These are "rarity" values from cards.json.
    private static final List<String> JUNK_CATEGORIES = List.of("Basic", "Curse", "Status");

    // Position of the "Category" column below. It's kept in the data but not shown on screen.
    private static final int CATEGORY_COLUMN = 7;

    public CardPanel(SaveFileManager saves) {
        super(saves,
            "Cards",
            "Pick rate = picked / times offered. Win rate = share of runs won with the card in your deck.",
            false,
            1,
            new String[]{"Card", "Picked", "Skipped", "Pick rate %", "Runs won", "Runs lost", "Win rate %", "Category"},
            new Class<?>[]{String.class, Long.class, Long.class, Double.class, Long.class, Long.class, Double.class, String.class},
            (all, character) -> {
                List<Object[]> out = new ArrayList<>();
                for (SaveQueries.CardRow r : SaveQueries.cards(all)) {
                    out.add(new Object[]{r.name(), r.picked(), r.skipped(), r.PickRate(),r.won(), r.lost(), r.WinRate(),
                        CardCatalog.category(r.id())});
                }
                return out;
            });

        addJunkButton(CATEGORY_COLUMN, JUNK_CATEGORIES, CardCatalog.isLoaded());
    }
}