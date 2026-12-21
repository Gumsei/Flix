// use an integer for version numbers
version = 2

cloudstream {
    language = "en"
    description = "FlixGaze movies and TV series"
    authors = listOf("Abin")

    /**
     * Status int as the following:
     * 0: Down
     * 1: Ok
     * 2: Slow
     * 3: Beta only
     */
    status = 1
    tvTypes = listOf("Movie", "TvSeries")
    iconUrl = "https://www.google.com/s2/favicons?domain=www.flixgaze.com&sz=%size%"
}
