/** `maxoperf ci` with command preparation-status; see the README for the parameters. Returns the result map. */
def call(Map args = [:]) {
    return new com.maxoperf.Cli(this).execute('preparation-status', args)
}
