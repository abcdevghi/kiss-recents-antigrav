package fr.neamar.kiss.pojo;

import fr.neamar.kiss.utils.UserHandle;

public abstract class Pojo {
    // Globally unique ID.
    // Usually starts with provider scheme, e.g. "app://" or "task://"
    public final String id;
    // How relevant is this record? The higher, the more prominent in recents
    public int relevance = 0;
    // User-displayable name for this pojo, e.g. app name
    private String name = "";

    public Pojo(String id) {
        this.id = id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    /**
     * ID to use in the history
     */
    public String getHistoryId() {
        return this.id;
    }

    public boolean isDisabled() {
        return false;
    }

    public UserHandle getUserHandle() {
        return UserHandle.OWNER;
    }

    /**
     * ID to use for custom icons
     */
    public String getCustomIconId() {
        return id;
    }
}
