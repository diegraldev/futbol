package tv.miptv.max.core.model;

/**
 * Canal deportivo 24/7 (no ligado a un partido concreto).
 * POJO inmutable: todos sus campos son finales y no exponen setters.
 */
public final class LiveChannel {

    public final String slug;
    public final String name;
    public final String category;
    public final String providerUrl;

    public LiveChannel(String slug, String name, String category, String providerUrl) {
        this.slug = slug == null ? "" : slug;
        this.name = name == null ? "" : name;
        this.category = category == null ? "" : category;
        this.providerUrl = providerUrl == null ? "" : providerUrl;
    }

    @Override
    public String toString() {
        return name;
    }
}
