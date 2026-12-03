package de.opennoodle.gallery.ui.design.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import de.opennoodle.gallery.ui.design.theme.Brand

/**
 * The logo petal by petal (app/src/main/res/drawable/logo.xml), so what draws it can move each one. In a [SIZE] by [SIZE] box;
 * the petals come from below, the left, the top, the upper right and the right.
 */
object Logo {
  const val SIZE = 35f

  class Petal(val path: Path, val color: Color)

  val petals: List<Petal> by lazy { PATHS.zip(Brand.petals) { d, color -> Petal(PathParser().parsePathString(d).toPath(), color) } }

  /** The whole logo, at rest, filling the draw scope's width. */
  fun DrawScope.drawLogo(alpha: Float = 1f) {
    scale(size.width / SIZE, pivot = Offset.Zero) {
      for (petal in petals) drawPath(petal.path, petal.color, alpha)
    }
  }

  private val PATHS = listOf(
    "M16.5215 18.7948C16.6436 18.7351 16.7638 18.6712 16.8813 18.6032C17.4263 18.286 18.155 17.9719 18.0005 18.9033C17.422 22.7332 19.1382 24.407 20.405 27.8911C21.0625 29.6412 20.7605 31.2829 19.9155 32.5651C17.4756 36.2676 11.7853 35.6156 10.1585 31.5052C8.09407 26.2891 11.3001 21.3384 16.5215 18.7948Z",
    "M16.3378 15.9009C16.4333 15.9965 16.5323 16.0887 16.6347 16.1772C17.1108 16.5877 17.64 17.171 16.6898 17.3146C12.7998 17.9583 11.7079 20.0774 8.72299 22.3364C7.23053 23.4908 5.54589 23.7161 4.04226 23.3237C-0.299532 22.1901 -1.4261 16.6777 2.05412 13.8891C6.47102 10.3503 12.2591 11.8128 16.3374 15.9009H16.3378Z",
    "M19.0855 14.8349C19.0223 14.9536 18.9634 15.0746 18.9095 15.1974C18.6587 15.7686 18.257 16.4429 17.8241 15.6004C15.9981 12.1681 13.6075 11.8041 10.4959 9.71599C8.91598 8.67951 8.17688 7.17695 8.09292 5.65208C7.8495 1.24911 12.8434 -1.50615 16.6209 0.880936C21.4149 3.90987 21.7865 9.76475 19.0855 14.8345V14.8349Z",
    "M20.9676 17.0704C20.8332 17.0481 20.6976 17.0307 20.5616 17.0182C19.9308 16.9604 19.1532 16.7941 19.8356 16.1296C22.5972 13.3648 22.2116 11.0205 23.2731 7.47103C23.7892 5.67589 25.0171 4.52185 26.4683 3.97223C30.6599 2.38462 34.8727 6.19451 33.7272 10.458C32.2733 15.8687 26.7152 18.0249 20.9676 17.0704Z",
    "M19.3827 19.518C19.3627 19.3857 19.338 19.2537 19.308 19.123C19.1689 18.5163 19.09 17.7391 19.9446 18.1708C23.4772 19.8941 25.6298 18.8096 29.3974 18.7037C31.2965 18.6308 32.794 19.4201 33.7754 20.6051C36.6093 24.0268 34.2191 29.1366 29.7332 29.3846C24.0407 29.6995 20.2339 25.1778 19.3827 19.518Z",
  )
}
