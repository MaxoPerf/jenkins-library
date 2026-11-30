# MaxoPerf Jenkins shared library

Run [MaxoPerf](https://maxoperf.com) load and browser tests from a Jenkins Pipeline, gate the build on the verdict,
and keep MaxoPerf resources as code, without installing a plugin. The library is a thin adapter around the
[`@maxoperf/cli`](https://www.npmjs.com/package/@maxoperf/cli) `ci` command.

This library and the **MaxoPerf Load Test** plugin are alternatives that define the same step names: install one.

## Requirements

- The Pipeline plugins (basic steps, durable task, shared libraries), **Credentials Binding** and **Plain
  Credentials**.
- On every agent that runs a MaxoPerf step: Node.js 20 or newer with `npm` on the step's `PATH`, and access to your
  npm registry.
- A MaxoPerf API key stored as a **Secret text** credential.

## Install

An administrator adds it under **Manage Jenkins → System → Global Trusted Pipeline Libraries**:

| Field | Value |
| --- | --- |
| Name | `maxoperf` |
| Default version | `v1` |
| Retrieval method | Modern SCM, Git, `https://github.com/MaxoPerf/jenkins-library.git` |

It must be a global **trusted** library. As a folder or untrusted library its calls are stopped by the script
sandbox.

## Use

```groovy
@Library('maxoperf@v1') _

pipeline {
  agent any
  environment {
    MAXOPERF_ACCOUNT_ID = 'acn-0123456789'
  }
  stages {
    stage('Load test') {
      steps {
        // projectId can be left out if the account has one project, or if the test file or a target names one
        maxoperfRun(credentialsId: 'maxoperf-api-key', projectId: 'prj-0123456789',
                    paths: '.maxoperf/tests/checkout.yml', onFailure: 'unstable')
      }
    }
  }
  post {
    always {
      junit testResults: "maxoperf-reports/${env.BUILD_NUMBER}/*.xml", allowEmptyResults: true // optional, needs the JUnit plugin
    }
  }
}
```

In a scripted Pipeline, call the steps inside a `node` block:

```groovy
node {
  checkout scm
  def r = maxoperfRun(credentialsId: 'maxoperf-api-key', accountId: 'acn-0123456789',
                      projectId: 'prj-0123456789', paths: '.maxoperf/tests/checkout.yml')
  echo "${r.status} ${r.reportUrl}"
}
```

Steps: `maxoperfRun`, `maxoperfPush`, `maxoperfApply`, `maxoperfPlan`, `maxoperfExport`, `maxoperfValidate`.

## Parameters

Unset and empty parameters are not sent, so the CLI default applies. An unknown parameter fails the step before
anything is installed or run.

| Parameter | Type | Meaning |
| --- | --- | --- |
| `credentialsId` | String | **Required.** Secret text credential with the API key |
| `accountId` | String | MaxoPerf account id; else the `MAXOPERF_ACCOUNT_ID` environment variable |
| `projectId`, `workspaceId` | String | Project and workspace |
| `paths` | String | Resource files or globs, one per line |
| `testIds`, `tags` | String | `run`: existing tests by id or tag |
| `configOverrides`, `vars` | String | `KEY=VALUE` lines |
| `wait` | Boolean | `run`: wait for the verdict (default `true`) |
| `cancelOnAbort` | Boolean | `run`: cancel started runs when the build is aborted (default `true`) |
| `failOn` | String | `criteria` (default) or `never` |
| `onFailure` | String | `failure` (default) or `unstable` |
| `timeoutMinutes` | Integer | `run`: minutes to wait per run (default 60) |
| `junitFile` | String | `run`: report path, default `maxoperf-reports/<BUILD_NUMBER>/junit-<random>.xml` |
| `prComment`, `githubCredentialsId` | Boolean, String | `run`: one GitHub pull request comment; the token is required |
| `noApply`, `noAdopt`, `allowRestart`, `dryRun`, `exitCode` | Boolean | The CLI flags of the same names |
| `target`, `source`, `lockTimeout`, `prune`, `kind`, `resource` | String | The CLI options of the same names |
| `apiBase` | String | API origin, default `https://app.maxoperf.com`. The key named by `credentialsId` is sent there |
| `cliPackage` | String | npm spec installed on the agent, default `@maxoperf/cli@1` |

## Verdict

| CLI exit | Build |
| --- | --- |
| 0 | success |
| 1 (criteria not met), 4 (pending changes) | `FAILURE`, or `UNSTABLE` with `onFailure: 'unstable'` |
| 2 (configuration), 3 (API or network), anything else | `FAILURE` |

A step returns a map: `schemaVersion`, `command`, `exitCode`, `passed`, `results` (one entry per test), `testId`,
`runId`, `status`, `reportUrl`, `output` (the `plan` and `export` documents), `message`, `cliSchemaVersion`. The
library adds no build-page panel; the plugin does.

## Security

- The API key and the GitHub token reach the CLI only as environment variables, bound with Credentials Binding and
  masked in the log. They are not in the environment of `npm install`.
- User values travel in a params file, never in a shell command line.
- `cliPackage` is code that runs on your agents with the API key. Unlike the plugin, where only administrators set
  it, anyone who can edit a Jenkinsfile can set it here.
- Anyone who can edit a job, its Jenkinsfile or its environment can run code with the credentials that job can use,
  for example through `NODE_OPTIONS`, `PATH` or `npm_config_registry`. Where job authors are not trusted, use
  folder-scoped credentials.

## Limitations

- **Windows agents:** aborting a build does not cancel the MaxoPerf runs it started, because the CLI gets no signal.
  Check the MaxoPerf console. Windows agents are otherwise supported by design but are not covered by automated
  tests.
- Abort cancels runs on Linux agents; macOS is expected to behave the same but is not covered by tests.
- Jenkins force-kills a process a few seconds after asking it to stop, so a run that is being started, or a slow
  cancel, can be cut off. Check the MaxoPerf console after an abort, and after losing an agent.
- A controller restart during a step is not tested: check the MaxoPerf console afterwards.
- `junit` marks a build `UNSTABLE` when the report has failures, even with `failOn: 'never'`.
- The CLI has no HTTP proxy support, so agents need direct access to the API.
- Steps inside a container step (Docker or Kubernetes `container`) are not tested.
