package com.maxoperf

import com.cloudbees.groovy.cps.NonCPS
import groovy.json.JsonOutput
import groovy.json.JsonSlurperClassic

/**
 * All library steps end here: validate the arguments, install the CLI into a private temp dir, run
 * {@code maxoperf ci} with a params file and gate on its exit code. No run, sync or gate logic.
 *
 * No user value is ever part of a shell string: values travel in the params file, and the constant scripts below read
 * environment variables.
 */
class Cli implements Serializable {
    private static final long serialVersionUID = 1L

    /**
     * Argument name to {@code maxoperf ci} params key. A parity test reads this map: keep one {@code name: 'key',} per
     * line. Names are public (Jenkinsfiles): additive only.
     */
    static final Map PARAM_KEYS = [
        projectId: 'project-id',
        workspaceId: 'workspace-id',
        paths: 'paths',
        testIds: 'test-ids',
        miniPerfApprovalFile: 'miniperf-approval-file',
        runId: 'run-id',
        reviewKey: 'review-key',
        requestId: 'request-id',
        authorizePreparation: 'authorize-preparation',
        authorizeLive: 'authorize-live',
        tags: 'tags',
        noApply: 'no-apply',
        noAdopt: 'no-adopt',
        allowRestart: 'allow-restart',
        dryRun: 'dry-run',
        exitCode: 'exit-code',
        target: 'target',
        source: 'source',
        lockTimeout: 'lock-timeout',
        prune: 'prune',
        kind: 'kind',
        resource: 'resource',
        apiBase: 'api-base',
        vars: 'vars',
        configOverrides: 'config-overrides',
        wait: 'wait',
        cancelOnAbort: 'cancel-on-abort',
        failOn: 'fail-on',
        timeoutMinutes: 'timeout-minutes',
        prComment: 'pr-comment',
        junitFile: 'junit',
    ]

    /** Arguments the library consumes itself. */
    static final List LIBRARY_ONLY = ['credentialsId', 'accountId', 'githubCredentialsId', 'cliPackage', 'onFailure']

    private final def script

    Cli(def script) {
        this.script = script
    }

    Map execute(String command, Map rawArgs) {
        // First: a typo such as `testId` would otherwise run every test in the repository.
        String problem = argumentProblem(rawArgs)
        if (problem) {
            script.error(problem)
        }
        Map args = setArguments(rawArgs)
        String onFailure = args.onFailure ?: 'failure'
        if (onFailure != 'failure' && onFailure != 'unstable') {
            script.error("MaxoPerf: onFailure must be 'failure' or 'unstable' (got '${onFailure}')")
        }
        if (!args.credentialsId) {
            script.error('MaxoPerf: credentialsId is required (a Secret text credential with the API key)')
        }
        String accountId = args.accountId ?: script.env.MAXOPERF_ACCOUNT_ID
        if (!accountId) {
            script.error('MaxoPerf: set the accountId argument or the MAXOPERF_ACCOUNT_ID environment variable')
        }
        if ('true'.equalsIgnoreCase(args.prComment) && !args.githubCredentialsId) {
            script.error('MaxoPerf: prComment needs githubCredentialsId')
        }
        String cliPackage = args.cliPackage ?: '@maxoperf/cli@1'
        if (!(cliPackage ==~ /(?!-)[@A-Za-z0-9._~:\/\\ -]+/)) {
            script.error("MaxoPerf: invalid cliPackage: ${cliPackage}")
        }
        if (!script.env.WORKSPACE_TMP) {
            script.error('MaxoPerf: run this step inside a node block')
        }

        String work = "${script.env.WORKSPACE_TMP}/maxoperf-${shortId()}"
        String params = paramsJson(command, args, "maxoperf-reports/${script.env.BUILD_NUMBER}/junit-${shortId()}.xml")
        boolean unix = script.isUnix()
        // Windows: cmd (and Node 22+ spawning git) would otherwise run a node.cmd or git.exe committed to the
        // workspace, with the API key.
        String noCwdExe = 'NoDefaultCurrentDirectoryInExePath=1'
        try {
            // npm and node get no MaxoPerf secret, even one the job put in its environment.
            script.withEnv(["MAXOPERF_DIR=${work}", "MAXOPERF_PKG=${cliPackage}", 'MAXOPERF_API_KEY=',
                            'MAXOPERF_ACCOUNT_ID=', 'MAXOPERF_GITHUB_TOKEN=', noCwdExe]) {
                install(unix, cliPackage)
            }
            script.writeFile(file: "${work}/params.json", text: params, encoding: 'UTF-8')

            List bindings = [script.string(credentialsId: args.credentialsId, variable: 'MAXOPERF_API_KEY')]
            if (args.githubCredentialsId) {
                bindings << script.string(credentialsId: args.githubCredentialsId, variable: 'MAXOPERF_GITHUB_TOKEN')
            }
            int exit = 0
            script.withCredentials(bindings) {
                script.withEnv(["MAXOPERF_DIR=${work}", "MAXOPERF_ACCOUNT_ID=${accountId}", noCwdExe]) {
                    exit = runCli(unix)
                }
            }
            return gate(command, work, exit, onFailure)
        } finally {
            script.dir(work) {
                script.deleteDir()
            }
        }
    }

    private void install(boolean unix, String cliPackage) {
        String version = (unix
            ? script.sh(returnStdout: true, script: 'node --version || true')
            : script.bat(returnStdout: true, script: '@node --version || exit /b 0')).trim()
        if (!supportedNode(version)) {
            script.error("MaxoPerf: Node.js 20+ is required on the agent (found: ${version ?: 'none'})")
        }
        int exit = unix
            ? script.sh(returnStatus: true, script: 'npm install --prefix "$MAXOPERF_DIR" "$MAXOPERF_PKG" --no-audit --no-fund --ignore-scripts')
            : script.bat(returnStatus: true, script: '@npm install --prefix "%MAXOPERF_DIR%" "%MAXOPERF_PKG%" --no-audit --no-fund --ignore-scripts')
        if (exit != 0) {
            script.error("MaxoPerf: could not install ${cliPackage} (npm exit ${exit})")
        }
    }

    // The working directory stays the caller's: resource paths and git detection depend on it.
    private int runCli(boolean unix) {
        return unix
            ? script.sh(returnStatus: true, script: 'node "$MAXOPERF_DIR/node_modules/@maxoperf/cli/dist/maxoperf.js" ci "$MAXOPERF_DIR/params.json" --result "$MAXOPERF_DIR/result.json"')
            : script.bat(returnStatus: true, script: '@node "%MAXOPERF_DIR%/node_modules/@maxoperf/cli/dist/maxoperf.js" ci "%MAXOPERF_DIR%/params.json" --result "%MAXOPERF_DIR%/result.json"')
    }

    /** Exit 0 passes; 1 (gate) and 4 (pending plan) may be softened to unstable; everything else fails. */
    private Map gate(String command, String work, int exit, String onFailure) {
        if (!script.fileExists("${work}/result.json")) {
            script.error("MaxoPerf: the CLI wrote no result file (exit ${exit}), see the log above")
        }
        Map result = parse(script.readFile(file: "${work}/result.json", encoding: 'UTF-8'))
        if (result == null) {
            script.error('MaxoPerf: the CLI result file is not valid JSON')
        }
        if (!String.valueOf(result.schemaVersion).startsWith('1.')) {
            script.error("MaxoPerf: unsupported result schemaVersion ${result.schemaVersion}; update the MaxoPerf library or cliPackage")
        }
        if (!(command in ['run', 'prepared-review', 'preparation-receipt']) && result.output) {
            script.echo(result.output.toString())
        }
        String message = result.message ?: ''
        if (message) {
            script.echo(message)
        }
        if (exit != 0) {
            if ((exit == 1 || exit == 4) && onFailure == 'unstable') {
                script.unstable(message ?: "MaxoPerf: exit ${exit}")
            } else {
                script.error(message ?: "MaxoPerf: exit ${exit}")
            }
        }
        return result
    }

    @NonCPS
    private static String argumentProblem(Map args) {
        for (entry in args) {
            String name = entry.key.toString()
            if (!PARAM_KEYS.containsKey(name) && !LIBRARY_ONLY.contains(name)) {
                return "MaxoPerf: unknown argument '${name}'"
            }
            def value = entry.value
            if (!(value == null || value instanceof CharSequence || value instanceof Boolean || value instanceof Number)) {
                return "MaxoPerf: argument '${name}' must be a string, number or boolean (lists are newline-separated strings)"
            }
        }
        return null
    }

    /** The arguments the caller set, as strings: null and empty mean not sent, so the CLI default applies. */
    @NonCPS
    private static Map setArguments(Map args) {
        Map out = [:]
        for (entry in args) {
            String value = entry.value == null ? '' : entry.value.toString()
            if (value) {
                out[entry.key.toString()] = value
            }
        }
        return out
    }

    /** The params file of {@code maxoperf ci}: a flat object of strings. Only {@code run} writes JUnit. */
    @NonCPS
    private static String paramsJson(String command, Map args, String defaultJunit) {
        Map params = [schemaVersion: '1.0', command: command]
        for (entry in args) {
            String key = PARAM_KEYS[entry.key]
            if (key) {
                params[key] = entry.value
            }
        }
        if (command != 'run') {
            params.remove('junit')
        } else if (!params.junit) {
            params.junit = defaultJunit
        }
        return JsonOutput.toJson(params)
    }

    /** Plain HashMap/ArrayList (serializable); null when the text is not a JSON object. */
    @NonCPS
    private static Map parse(String json) {
        try {
            def document = new JsonSlurperClassic().parseText(json)
            return document instanceof Map ? document : null
        } catch (Exception ignored) {
            return null
        }
    }

    @NonCPS
    private static boolean supportedNode(String version) {
        def match = (version =~ /^v(\d+)\./)
        return match.find() && (match.group(1) as int) >= 20
    }

    @NonCPS
    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8)
    }
}
