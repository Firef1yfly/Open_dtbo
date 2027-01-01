# KSU 同源：启用 R8 全量优化与资源收缩时的最小规则。
# kotlinx.serialization 通过编译器生成 $serializer，R8 默认规则已覆盖；不额外 -keep 整个包。
-optimizationpasses 5
