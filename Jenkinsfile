pipeline {
  agent any
  tools { jdk 'jdk-17' } // jdk 17버전

  environment {
    APP_VERSION = '1.0.0'
    BUILD_DATE  = sh(script: 'date +%y%m%d.%H%M%S', returnStdout: true).trim()
    TAG         = "${APP_VERSION}-${BUILD_DATE}"
    IMAGE       = 'seunghoshin/deploy-demo'
    RELEASE_URL = 'https://github.com/ShinSeungHo1/deploy-demo-release.git'
  }

  stages {
    stage('소스빌드') {
        steps {
          sh 'chmod +x ./gradlew'
          sh './gradlew clean build'
        }
    }

    stage('이미지 빌드 / 푸시') {
      steps {
        withCredentials([usernamePassword(credentialsId: 'docker_password', usernameVariable: 'DH_USER', passwordVariable: 'DH_TOKEN')]) {
          sh 'echo "$DH_TOKEN" | docker login -u "$DH_USER" --password-stdin'
        }

        sh "docker build -t ${IMAGE}:${TAG} ."
        sh "docker push ${IMAGE}:${TAG}"
      }
      post {
        always {
          sh 'docker logout'
          sh "docker rmi ${IMAGE}:${TAG} || true"
        }
      }
    }

    stage('릴리즈 저장소 체크 아웃') {
      steps {
        dir('release') {
          git branch: 'main', url: "${RELEASE_URL}"
        }
      }
    }

    stage('태크 수정 커밋') {
      steps {
        dir('release') {
          sh """
            sed -i 's|^ tag:.*| tag: "${TAG}"|' helm/deploy-demo/values-dev.yaml
            git config user.name 'jenkins'
            git config user.email 'jenkins
            git add helm/deploy-demo/values-dev.yaml
            git commit -m '[deploy] depoy-demo ${TAG}'
          """
          withCredentials([usernamePassword(credentialIds: 'github-token', usernameVaribale: 'GH_USER', passwordVariables: 'GH_TOKEN')]) {
            sh 'git push https://$GH_USER:$GH_TOKEN@github.com/ShinSeungHo1/deploy-demo-release.git HEAD:main'
          }
        }
      }
    }

    stage('핼름 베포') {
      steps {
        withCredentials([file(credentialsId: 'k8s_master_config', variable: 'KUBECONFIG')]) {
          sh """
            helm upgrade --install deploy-demo ./release/helm/deploy-demo \\
            -f ./release/helm/deploy-demo/values-dev.yaml -n demo-dev \\
            --set image.tag=${TAG} --wait --timeout 5m
          """
        }
      }
    }
  }
}