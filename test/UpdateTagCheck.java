package com.carlosrpg.mapscluster;

/** Self-check of the release-tag rule; patch.sh runs it on every build. */
public final class UpdateTagCheck {
    public static void main(String[] a) {
        check(UpdateTag.build("maps-26.49.01.1032234246-build17") == 17);
        check(UpdateTag.build("maps-26.49.01.1032234246-dev") == 0);
        check(UpdateTag.build("maps-input") == 0);
        check(UpdateTag.build(null) == 0);
        System.out.println("UpdateTag ok");
    }

    private static void check(boolean ok) { if (!ok) throw new AssertionError(); }
}
