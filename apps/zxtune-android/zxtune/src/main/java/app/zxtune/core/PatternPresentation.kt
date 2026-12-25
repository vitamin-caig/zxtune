package app.zxtune.core

interface PatternPresentation {
    /**
     * Pattern rows as text, empty if unavailable, or null if unsupported or already released.
     * @throws IllegalArgumentException if [pattern] is negative
     */
    fun getPatternPresentation(pattern: Int): String?
}
