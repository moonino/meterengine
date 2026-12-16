# 이 클러스터 전용 접속 파일만 쓴다. 셸에 다른 클러스터의 KUBECONFIG가 잡혀 있어도 그쪽을 건드리지 않게 한다.
# bash와 zsh 어느 쪽에서 불러도 이 파일의 자리를 찾는다.
KUBERNETES_HOME="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")/.." && pwd)"
export KUBECONFIG="$KUBERNETES_HOME/.kubeconfig"
export CLUSTER_NAME=meterengine
export NAMESPACE=meterengine
