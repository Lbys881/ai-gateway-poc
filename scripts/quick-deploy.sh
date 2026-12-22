#!/bin/bash
# AI Gateway 快速部署一键脚本
# 使用: bash quick-deploy.sh [docker|local|k8s]

set -e

MODE=${1:-"local"}

RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

echo -e "${GREEN}=== AI Gateway 快速部署 ===${NC}"
echo "模式: $MODE"

# 检查 API Key
if [ -z "$DEEPSEEK_KEY" ]; then
    echo -e "${YELLOW}⚠️  DEEPSEEK_KEY 未设置${NC}"
    read -p "请输入 DeepSeek API Key (回车跳过): " DEEPSEEK_KEY
fi

case "$MODE" in
    local)
        echo "--- 本地模式 ---"
        java -version 2>/dev/null || { echo -e "${RED}需要 JDK 17+${NC}"; exit 1; }
        mvn -version 2>/dev/null || { echo -e "${RED}需要 Maven 3.9+${NC}"; exit 1; }

        echo "1. 编译..."
        mvn clean package -DskipTests -q

        echo "2. 启动..."
        DEEPSEEK_KEY=$DEEPSEEK_KEY java -jar target/ai-gateway-poc-0.1.0.jar
        ;;

    docker)
        echo "--- Docker 模式 ---"
        docker version 2>/dev/null || { echo -e "${RED}Docker 未安装${NC}"; exit 1; }

        echo "1. 构建镜像..."
        docker build -t ai-gateway-poc:latest .

        echo "2. 启动容器..."
        mkdir -p data
        docker run -d \
            --name ai-gateway \
            -p 8080:8080 \
            -e DEEPSEEK_KEY="$DEEPSEEK_KEY" \
            -v $(pwd)/data:/app/data \
            --restart unless-stopped \
            ai-gateway-poc:latest

        echo -e "${GREEN}✅ 启动完成${NC}"
        echo "   看板: http://localhost:8080/admin.html"
        echo "   日志: docker logs -f ai-gateway"
        ;;

    k8s)
        echo "--- Kubernetes 模式 ---"
        kubectl version --client 2>/dev/null || { echo -e "${RED}kubectl 未安装${NC}"; exit 1; }

        echo "1. 创建 Secret..."
        kubectl create secret generic ai-gateway-secrets \
            --from-literal=deepseek-key="$DEEPSEEK_KEY" --dry-run=client -o yaml | kubectl apply -f -

        echo "2. 应用 Deployment..."
        kubectl apply -f k8s-deployment.yaml

        echo -e "${GREEN}✅ 部署完成${NC}"
        echo "   查看状态: kubectl get pods -l app=ai-gateway"
        echo "   日志: kubectl logs -f deployment/ai-gateway"
        ;;

    *)
        echo -e "${RED}未知模式: $MODE${NC}"
        echo "可用: local | docker | k8s"
        exit 1
        ;;
esac
