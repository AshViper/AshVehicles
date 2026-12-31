import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import com.ashvehicles.aircraft.AircraftDefinition;
import java.nio.file.*;

/** Decode aircraft definition files with the game's own codec, outside the game (Gradle is locked while it runs). */
public class DefCheck {
    public static void main(String[] args) throws Exception {
        for (String a : args) {
            var json = JsonParser.parseString(Files.readString(Path.of(a)));
            var r = AircraftDefinition.CODEC.parse(JsonOps.INSTANCE, json);
            System.out.println(Path.of(a).getFileName() + "  " + r.result().map(d -> "OK  seats " + d.airframe().seats().size()
                    + "  stations " + d.stations().size()).orElse("FAILED " + r.error().map(Object::toString).orElse("")));
        }
    }
}
