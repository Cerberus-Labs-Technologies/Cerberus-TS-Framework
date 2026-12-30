pipeline {
    agent { label 'cerberus-builder' }

    options {
        timestamps()
        disableConcurrentBuilds()
        buildDiscarder(logRotator(numToKeepStr: '20'))
        skipDefaultCheckout(true)
    }



    triggers {
        githubPush()
    }

    environment {
        REGISTRY = 'registry.cerberus-labs.tech'
        IMAGE_NAME = 'cerberus/cerberus-ts-framework'
        BUILDER = 'cerberus-multiarch'
    }

    stages {
        stage('Checkout') {
            steps {
                checkout scm
                script {
                    env.GIT_SHA = sh(script: 'git rev-parse HEAD', returnStdout: true).trim()
                    env.IMAGE_TAG = "sha-${env.GIT_SHA}"

                    // Bei einem klassischen Pipeline-Job ist BRANCH_NAME oft nicht gesetzt.
                    // Deshalb prüfen wir den ausgecheckten Commit gegen origin/main.
                    env.IS_MAIN = (
                        !env.CHANGE_ID &&
                        sh(
                            script: 'git rev-parse --verify refs/remotes/origin/main >/dev/null 2>&1 && test "$(git rev-parse HEAD)" = "$(git rev-parse refs/remotes/origin/main)"',
                            returnStatus: true
                        ) == 0
                    ).toString()

                    echo "Building commit: ${env.GIT_SHA}"
                    echo "Main-Branch-Commit: ${env.IS_MAIN}"
                }
            }
        }

        stage('Build & Tests') {
            steps {
                sh '''
                    set -eu
                    chmod +x gradlew
                    ./gradlew clean build --no-daemon --console=plain
                '''
            }
        }

        stage('Pelican Validation') {
            steps {
                sh 'python3 tools/test_pelican.py'
            }
        }

        stage('Prepare Docker Buildx') {
            steps {
                sh '''
                    set -eu
                    docker buildx inspect "$BUILDER" >/dev/null 2>&1 || \
                      docker buildx create --name "$BUILDER" --driver docker-container \
                        --buildkitd-config infra/jenkins-agent/buildkitd.toml
                    docker buildx inspect "$BUILDER" --bootstrap
                '''
            }
        }

        stage('Build Docker AMD64') {
            steps {
                sh '''
                    set -eu
                    docker buildx build \
                      --builder "$BUILDER" \
                      --platform linux/amd64 \
                      --file deploy/pelican/Dockerfile \
                      --tag cerberus-ts:ci \
                      --load --progress=plain .
                '''
            }
        }

        stage('Runtime Integration Test') {
            steps {
                sh '''
                    set -eu
                    ./gradlew installDist --no-daemon --console=plain
                    python3 tools/test_pelican.py \
                      --distribution build/install/cerberus-ts
                '''
            }
        }

        stage('Docker Image Smoke Test') {
            steps {
                sh '''
                    set -eu
                    docker run --rm cerberus-ts:ci \
                      /opt/cerberus/app/bin/cerberus-ts --help
                '''
            }
        }

        stage('Publish Maven to Nexus') {
            when {
                expression { env.IS_MAIN == 'true' }
            }
            steps {
                withCredentials([
                    usernamePassword(
                        credentialsId: 'nexus-publisher',
                        usernameVariable: 'NEXUS_USERNAME',
                        passwordVariable: 'NEXUS_PASSWORD'
                    )
                ]) {
                    sh '''
                        set -eu
                        ./gradlew publishLibraryPublicationToNexusRepository \
                          --no-daemon --console=plain
                    '''
                }
            }
        }

        stage('Publish Docker to Nexus') {
            when {
                expression { env.IS_MAIN == 'true' }
            }
            steps {
                withCredentials([
                    usernamePassword(
                        credentialsId: 'nexus-publisher',
                        usernameVariable: 'NEXUS_USERNAME',
                        passwordVariable: 'NEXUS_PASSWORD'
                    )
                ]) {
                    sh '''
                        set +x
                        set -eu

                        export BUILDX_CONFIG="$HOME/.docker/buildx"
                        export DOCKER_CONFIG="$(mktemp -d)"
                        chmod 700 "$DOCKER_CONFIG"
                        trap 'docker logout "$REGISTRY" >/dev/null 2>&1 || true; rm -rf "$DOCKER_CONFIG"' EXIT

                        printf '%s' "$NEXUS_PASSWORD" | \
                          docker login "$REGISTRY" \
                            --username "$NEXUS_USERNAME" \
                            --password-stdin

                        docker buildx build \
                          --builder "$BUILDER" \
                          --platform linux/amd64,linux/arm64 \
                          --file deploy/pelican/Dockerfile \
                          --tag "$REGISTRY/$IMAGE_NAME:latest" \
                          --tag "$REGISTRY/$IMAGE_NAME:$IMAGE_TAG" \
                          --push --progress=plain .
                    '''
                }
            }
        }
    }

    post {
        always {
            archiveArtifacts(
                artifacts: 'build/distributions/*.zip,build/distributions/*.tar',
                allowEmptyArchive: true,
                fingerprint: true
            )
            junit(
                testResults: '**/build/test-results/test/*.xml',
                allowEmptyResults: true
            )
        }
        success {
            echo "Cerberus TS build succeeded for ${env.GIT_SHA ?: 'unknown commit'}"
        }
        failure {
            echo 'Cerberus TS build, test, or publish failed.'
        }
    }
}
