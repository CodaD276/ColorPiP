package com.local.colorpip.core;

/** Closed vocabulary for the controls currently bound by Shell. */
public enum ControlSource {
    UNKNOWN, COLORPIP, PLAYER;

    public static final String KEY = "control_source";

    public static ControlSource parse(String value) {
        if (COLORPIP.name().equals(value)) return COLORPIP;
        if (PLAYER.name().equals(value)) return PLAYER;
        return UNKNOWN;
    }
}
