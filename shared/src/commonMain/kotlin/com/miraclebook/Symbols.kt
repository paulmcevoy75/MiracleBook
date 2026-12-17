package com.miraclebook

/** Musical markings that can be stamped on a page (text based, so they render on every device). */
val SYMBOL_GROUPS: List<Pair<String, List<String>>> = listOf(
    "Dynamics" to listOf("ppp", "pp", "p", "mp", "mf", "f", "ff", "fff", "sfz", "fp", "sf", "cresc.", "dim.", "decresc.", "<", ">", "subito p", "poco a poco"),
    "Accidentals" to listOf("♯", "♭", "♮", "x", "𝄪", "♭♭"),
    "Notes & rests" to listOf("♩", "♪", "♫", "♬", "𝄽", "𝄾", "𝄿", "♩=", "|", "||", "|||"),
    "Repeats & navigation" to listOf("|:", ":|", "1.", "2.", "3.", "D.S.", "D.C.", "al Coda", "al Fine", "Fine", "Coda", "To Coda", "§", "⊕", "x2", "x3", "x4", "Vamp", "Repeat", "Segno", "Open", "Close", "Tag", "Last time"),
    "Tempo" to listOf("Grave", "Largo", "Adagio", "Andante", "Moderato", "Allegretto", "Allegro", "Vivace", "Presto", "rit.", "rall.", "accel.", "a tempo", "Tempo I", "Swing", "Straight", "Latin", "Ballad", "Bossa", "Shuffle"),
    "Articulation" to listOf("stacc.", "legato", "marc.", "accent", "tenuto", "∩", "^", "-", ".", "slur", "tie", "gliss.", "trill", "tr", "mord.", "turn", "bend", "slide", "hammer", "pull"),
    "Pitch & playing" to listOf("8va", "8vb", "15ma", "loco", "pizz.", "arco", "mute", "con sord.", "senza sord.", "tutti", "solo", "soli", "tacet", "break", "stop time", "fill", "unis.", "div.", "cue", "ad lib."),
    "Fingering & strings" to listOf("1", "2", "3", "4", "5", "T", "P", "I", "M", "A", "①", "②", "③", "④", "⑤", "⑥", "I (pos)", "V (pos)", "VII (pos)", "IX (pos)", "XII (pos)", "CI", "CII", "CIII"),
    "Chords" to listOf("C", "D", "E", "F", "G", "A", "B", "m", "7", "maj7", "m7", "dim", "aug", "sus4", "9", "13", "m7♭5", "alt", "/"),
    "Rehearsal" to listOf("A", "B", "C", "D", "E", "F", "Intro", "Verse", "Chorus", "Bridge", "Outro", "Head", "Solos", "Turnaround", "Ending", "!", "?", "★", "→", "↑", "↓", "✓"),
)

val ALL_SYMBOLS: List<String> = SYMBOL_GROUPS.flatMap { it.second }.distinct()

val ANN_COLORS = listOf(0xFF000000, 0xFFD32F2F, 0xFF1976D2, 0xFF388E3C, 0xFFF57C00, 0xFF7B1FA2)
