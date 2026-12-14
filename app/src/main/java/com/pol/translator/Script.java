package com.pol.translator;

/** Tells Persian from Korean by the letters used. */
final class Script {
    /** @return TRUE for Persian, FALSE for Korean, null if unclear */
    static Boolean isPersian(String s) {
        int ko = 0, fa = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ((c >= 0xAC00 && c <= 0xD7A3) || (c >= 0x1100 && c <= 0x11FF) || (c >= 0x3130 && c <= 0x318F)) ko++;
            else if (c >= 0x0620 && c <= 0x06D3) fa++;
        }
        if (ko > fa) return Boolean.FALSE;
        if (fa > ko) return Boolean.TRUE;
        return null;
    }
}
