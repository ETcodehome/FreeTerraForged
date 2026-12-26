package etcodehome.freeterraforged.data.worldgen.preset.settings;

public class GenericBooleanSetting {
    public String settingsToken;
    public String resolvedToken;
    public boolean defaultValue;

    public GenericBooleanSetting(String settingsToken, String rawToken, boolean defaultValue){
        this.settingsToken = settingsToken;
        this.resolvedToken = "freeterraforged." + rawToken;
        this.defaultValue = defaultValue;
    }

}
