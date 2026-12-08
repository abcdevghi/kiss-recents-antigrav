package fr.neamar.kiss.pojo;

public class PojoWithTags extends Pojo {
    // Resident memory of the running app in kB, 0 when it is not running or unknown
    public long rssKb = 0;

    PojoWithTags(String id) {
        super(id);
    }
}
