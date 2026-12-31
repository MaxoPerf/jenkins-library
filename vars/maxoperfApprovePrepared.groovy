/** `maxoperf ci` with command approve-prepared; see the README for the parameters. Returns the result map. */
def call(Map args = [:]) {
    return new com.maxoperf.Cli(this).execute('approve-prepared', args)
}
