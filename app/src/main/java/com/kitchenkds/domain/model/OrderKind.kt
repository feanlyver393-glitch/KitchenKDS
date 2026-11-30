package com.kitchenkds.domain.model

/**
 * NEW     = [주문서]   新下单，卡片头部用深天蓝
 * REPRINT = [재주문서] 重打/补打，卡片头部用警示黄（后厨必须一眼区分，防止重复出餐）
 * UNKNOWN = 关键字缺失时的兜底，按 NEW 处理但打灰色角标
 */
enum class OrderKind {
    NEW,
    REPRINT,

    /**
     * 【V5.5】Easy POS 前台移桌帧：
     *   ! [테이블이동]
     *   -3      ← 源桌
     *   -7      ← 目标桌
     *   카스 1
     * 这类帧不进 LineParser 的桌号兜底，桌号由帧内两行 -N 指定。
     */
    TABLE_MOVE,
    UNKNOWN
}
