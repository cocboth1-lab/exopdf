package app.exopdf.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.exopdf.R

/** Phosphor icons (MIT), converted to vector drawables at build-setup time. */
object Ph {
    val arrowLeft = R.drawable.ph_arrow_left
    val undo = R.drawable.ph_arrow_u_up_left
    val redo = R.drawable.ph_arrow_u_up_right
    val gear = R.drawable.ph_gear_six
    val search = R.drawable.ph_magnifying_glass
    val penNib = R.drawable.ph_pen_nib
    val pencil = R.drawable.ph_pencil_simple
    val folderOpen = R.drawable.ph_folder_open
    val filePlus = R.drawable.ph_file_plus
    val stack = R.drawable.ph_stack
    val dotsV = R.drawable.ph_dots_three_vertical
    val dots = R.drawable.ph_dots_three
    val home = R.drawable.ph_house_simple
    val homeFill = R.drawable.ph_house_simple_fill
    val folder = R.drawable.ph_folder_simple
    val folderFill = R.drawable.ph_folder_simple_fill
    val wrench = R.drawable.ph_wrench
    val wrenchFill = R.drawable.ph_wrench_fill
    val star = R.drawable.ph_star
    val starFill = R.drawable.ph_star_fill
    val cursor = R.drawable.ph_cursor
    val textT = R.drawable.ph_text_t
    val imageSquare = R.drawable.ph_image_square
    val shapes = R.drawable.ph_shapes
    val signature = R.drawable.ph_signature
    val rectangle = R.drawable.ph_rectangle
    val rectangleFill = R.drawable.ph_rectangle_fill
    val marker = R.drawable.ph_highlighter_circle
    val files = R.drawable.ph_files
    val caretLeft = R.drawable.ph_caret_left
    val caretRight = R.drawable.ph_caret_right
    val caretDown = R.drawable.ph_caret_down
    val textAa = R.drawable.ph_text_aa
    val warning = R.drawable.ph_warning
    val warningFill = R.drawable.ph_warning_fill
    val alignLeft = R.drawable.ph_text_align_left
    val alignCenter = R.drawable.ph_text_align_center
    val alignRight = R.drawable.ph_text_align_right
    val eye = R.drawable.ph_eye
    val eyeSlash = R.drawable.ph_eye_slash
    val lock = R.drawable.ph_lock_simple
    val lockOpen = R.drawable.ph_lock_simple_open
    val bezier = R.drawable.ph_bezier_curve
    val x = R.drawable.ph_x
    val check = R.drawable.ph_check
    val checks = R.drawable.ph_checks
    val checkCircleFill = R.drawable.ph_check_circle_fill
    val rotate = R.drawable.ph_arrow_clockwise
    val copy = R.drawable.ph_copy
    val export = R.drawable.ph_export
    val trash = R.drawable.ph_trash
    val image = R.drawable.ph_image
    val images = R.drawable.ph_images
    val lockKey = R.drawable.ph_lock_key
    val fingerprint = R.drawable.ph_fingerprint
    val arrowsIn = R.drawable.ph_arrows_in
    val stackSimple = R.drawable.ph_stack_simple
    val firstAid = R.drawable.ph_first_aid_kit
    val textbox = R.drawable.ph_textbox
    val code = R.drawable.ph_code
    val info = R.drawable.ph_info
    val offline = R.drawable.ph_cell_signal_slash
    val floppy = R.drawable.ph_floppy_disk
    val share = R.drawable.ph_share_network
    val sliders = R.drawable.ph_sliders_horizontal
    val textB = R.drawable.ph_text_b
    val circle = R.drawable.ph_circle
    val circleFill = R.drawable.ph_circle_fill
    val line = R.drawable.ph_line_segment
    val square = R.drawable.ph_square
    val plus = R.drawable.ph_plus
    val deviceMobile = R.drawable.ph_device_mobile
    val sun = R.drawable.ph_sun
    val moon = R.drawable.ph_moon
    val minus = R.drawable.ph_minus
    val filePdf = R.drawable.ph_file_pdf
    val history = R.drawable.ph_clock_counter_clockwise
    val grid = R.drawable.ph_squares_four
    val arrow = R.drawable.ph_arrow_up_right
    val fileDoc = R.drawable.ph_file_doc
    val fileXls = R.drawable.ph_file_xls
    val scan = R.drawable.ph_scan
    val deselect = R.drawable.ph_selection_slash
    val fileText = R.drawable.ph_file_text
    val bucket = R.drawable.ph_paint_bucket
    val checkSquare = R.drawable.ph_check_square
    val palette = R.drawable.ph_palette
    val expand = R.drawable.ph_arrows_out_simple
    val link = R.drawable.ph_link
    val crop = R.drawable.ph_crop
    val bookmarkSimple = R.drawable.ph_bookmark_simple
    val bookmarksSimple = R.drawable.ph_bookmarks_simple
    val chatCircleText = R.drawable.ph_chat_circle_text
    val chatCenteredText = R.drawable.ph_chat_centered_text
    val stamp = R.drawable.ph_stamp
    val sealCheck = R.drawable.ph_seal_check
    val radioButton = R.drawable.ph_radio_button
    val caretCircleDown = R.drawable.ph_caret_circle_down
    val calendarBlank = R.drawable.ph_calendar_blank
    val waveSine = R.drawable.ph_wave_sine
    val rows = R.drawable.ph_rows
    val textIndent = R.drawable.ph_text_indent
    val textOutdent = R.drawable.ph_text_outdent
    val arrowUp = R.drawable.ph_arrow_up
    val arrowDown = R.drawable.ph_arrow_down
    val sparkle = R.drawable.ph_sparkle
    val resize = R.drawable.ph_resize
    val swap = R.drawable.ph_swap
    val shuffle = R.drawable.ph_shuffle
    val arrowsDownUp = R.drawable.ph_arrows_down_up
    val listBullets = R.drawable.ph_list_bullets
    val hand = R.drawable.ph_hand
    val camera = R.drawable.ph_camera
    val columns = R.drawable.ph_columns
    val bookOpenText = R.drawable.ph_book_open_text
    val textUnderline = R.drawable.ph_text_underline
    val textStrikethrough = R.drawable.ph_text_strikethrough
    val notePencil = R.drawable.ph_note_pencil
    val hash = R.drawable.ph_hash
    val drop = R.drawable.ph_drop
    val listNumbers = R.drawable.ph_list_numbers
    val arrowSquareOut = R.drawable.ph_arrow_square_out
    val cornersOut = R.drawable.ph_corners_out
    val eraser = R.drawable.ph_eraser
    val xCircle = R.drawable.ph_x_circle
    val arrowRight = R.drawable.ph_arrow_right
}

@Composable
fun PhIcon(@DrawableRes id: Int, modifier: Modifier = Modifier, tint: Color = Color.Unspecified, size: Dp = 22.dp) {
    Icon(
        painter = painterResource(id),
        contentDescription = null,
        modifier = modifier.size(size),
        tint = if (tint == Color.Unspecified) LocalContentColor.current else tint,
    )
}
