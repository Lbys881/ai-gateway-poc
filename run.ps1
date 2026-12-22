# 本地运行前设环境变量（PowerShell）
# 在当前终端会话生效，关掉就失效——安全
# 把下面的 YOUR_DEEPSEEK_KEY 替换成你自己的
$env:DEEPSEEK_KEY = "YOUR_DEEPSEEK_KEY_HERE"
$env:OPENAI_KEY = ""

# 然后跑
mvn spring-boot:run
