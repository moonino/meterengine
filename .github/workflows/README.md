# 워크플로

- 이 디렉터리에서 도는 것은 아래 표.
- 이 포크는 원래 팀의 AWS 계정에 배포하지 않는다. 그 계정으로 배포하던 워크플로는 지웠다.

| 워크플로 | 언제 | 무엇을 |
| --- | --- | --- |
| `ci.yml` | PR, merge queue, main과 develop push | 바뀐 쪽의 빌드와 시험만 돌린다. AWS 자원을 만들거나 부르지 않는다 |
| `backend-deploy.yml` | transition에 `backend/`가 바뀐 머지 | 시험을 통과하면 이미지를 이 포크의 ECR에 올리고, 배포 구성 저장소([moonino/meterengine-deploy](https://github.com/moonino/meterengine-deploy))의 태그를 바꾼다. 클러스터에는 Argo CD가 올린다 |
