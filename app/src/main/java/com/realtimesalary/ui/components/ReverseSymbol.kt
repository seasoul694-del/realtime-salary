package com.realtimesalary.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * 底栏「首页」右侧的逆转符号：两根方向相反的箭头，表示这一格下面有两个页面。
 *
 * 对应排期计划书 6.1 表第 2 行与设计文档 5.1 表第 3、4 行。设计文档明确「用两根方向相反的
 * 箭头绘制，不引入图标库」，因此这里用 [Canvas] 直接画，不新增依赖，也不用文字符号凑形状，
 * 依据计划书 9.4 的依赖清单不含任何图标库。
 *
 * 颜色由调用方传入，本组件不含任何色值常量，供底栏按选中态给出主紫或弱文字，
 * 依据设计文档 5.1 表第 4 行「选中时主紫，未选中时弱文字」。
 *
 * @param tint 线条颜色。
 * @param size 符号的外接方形边长，默认 12dp；右侧说明文字为 `AppType.Caption` 13sp，视觉上略小。
 */
@Composable
fun ReverseSymbol(
    tint: Color,
    modifier: Modifier = Modifier,
    size: Dp = 12.dp,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val strokeWidth = (h * 0.14f).coerceAtLeast(1f)
        val head = h * 0.30f
        val halfHead = w * 0.20f
        val left = w * 0.26f
        val right = w * 0.74f

        // 左箭头向上：竖线加一个开口向上的三角，三角用描边避免填充吃掉细线。
        drawLine(
            color = tint,
            start = androidx.compose.ui.geometry.Offset(left, h * 0.94f),
            end = androidx.compose.ui.geometry.Offset(left, h * 0.06f),
            strokeWidth = strokeWidth,
        )
        val upHead = androidx.compose.ui.graphics.Path().apply {
            fillType = PathFillType.NonZero
            moveTo(left, h * 0.06f)
            lineTo(left - halfHead, h * 0.06f + head)
            lineTo(left + halfHead, h * 0.06f + head)
            close()
        }
        drawPath(path = upHead, color = tint, style = Stroke(width = strokeWidth))

        // 右箭头向下：竖线加一个开口向下的三角。
        drawLine(
            color = tint,
            start = androidx.compose.ui.geometry.Offset(right, h * 0.06f),
            end = androidx.compose.ui.geometry.Offset(right, h * 0.94f),
            strokeWidth = strokeWidth,
        )
        val downHead = androidx.compose.ui.graphics.Path().apply {
            fillType = PathFillType.NonZero
            moveTo(right, h * 0.94f)
            lineTo(right - halfHead, h * 0.94f - head)
            lineTo(right + halfHead, h * 0.94f - head)
            close()
        }
        drawPath(path = downHead, color = tint, style = Stroke(width = strokeWidth))
    }
}
