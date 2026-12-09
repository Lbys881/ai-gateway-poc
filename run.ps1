# 本地运行前设环境变量（PowerShell）
# 在当前终端会话生效，关掉就失效——安全
$env:DEEPSEEK_KEY = "sk-86897643f3314e519cd6063aedc1de99"
# 第二个 provider 暂时不需要，设空就行
$env:OPENAI_KEY = ""

# 然后跑
mvn spring-boot:run
