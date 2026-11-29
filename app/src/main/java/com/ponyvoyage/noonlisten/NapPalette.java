package com.ponyvoyage.noonlisten;

/** The two color schemes from the 午休计划 preview. Both use light page backgrounds. */
enum NapPalette {
    MIST(false), BURGUNDY(true);

    final int background, card, text, muted, accent, onAccent, line, raised, focus;
    final int planSurface, planInk, planDetail, listenLine, quietLine, progressTrack;
    final int artwork;

    NapPalette(boolean wine) {
        background = wine ? 0xFFF6F4F1 : 0xFFF8F7F3;
        card = wine ? 0xFFFFFDFA : 0xFFFFFEFB;
        text = wine ? 0xFF272528 : 0xFF293A42;
        muted = wine ? 0xFF635C60 : 0xFF53636A;
        accent = wine ? 0xFF612F42 : 0xFF496674;
        onAccent = wine ? 0xFFFFFCF5 : 0xFFFFFEFB;
        line = wine ? 0xFFDCD5D3 : 0xFFD8DFDD;
        raised = wine ? 0xFFECE7E5 : 0xFFE7EDEB;
        focus = wine ? 0xFF9C6577 : 0xFF547988;

        planSurface = wine ? 0xFF3C202D : 0xFFE7EDEE;
        planInk = wine ? onAccent : text;
        planDetail = wine ? 0xFFE4D5D9 : 0xFF50636B;
        listenLine = wine ? 0xFFF2DFE3 : 0xFF6A838E;
        quietLine = wine ? 0xFF987888 : 0xFFB8C9CD;
        progressTrack = wine ? 0xFFE7E0DF : 0xFFE1E7E5;
        artwork = wine ? R.drawable.noon_folio : R.drawable.noon_folio_mist;
    }
}
