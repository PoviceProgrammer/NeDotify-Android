package ru.nedotify.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/** Native vectors from the upstream icon sets listed in assets/licenses. */
internal object AppIcons {
    // Lucide
    val Home: ImageVector by vector("Home", defaultStroke = 2f) {
        shape("M15 21v-8a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1v8", filled = false)
        shape("M3 10a2 2 0 0 1 .709-1.528l7-5.999a2 2 0 0 1 2.582 0l7 5.999A2 2 0 0 1 21 10v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z", filled = false)
    }
    val Search: ImageVector by vector("Search", defaultStroke = 2f) {
        shape("M3 11a8 8 0 1 0 16 0a8 8 0 1 0 -16 0Z", filled = false)
        shape("m21 21-4.3-4.3", filled = false)
    }
    val Library: ImageVector by vector("Library", defaultStroke = 2f) {
        shape("M4 3H10Q11 3 11 4V20Q11 21 10 21H4Q3 21 3 20V4Q3 3 4 3Z", filled = false)
        shape("M7 3v18", filled = false)
        shape("M20.4 18.9c.2.5-.1 1.1-.6 1.3l-1.9.7c-.5.2-1.1-.1-1.3-.6L11.1 5.1c-.2-.5.1-1.1.6-1.3l1.9-.7c.5-.2 1.1.1 1.3.6Z", filled = false)
    }
    val Back: ImageVector by vector("Back", autoMirror = true, defaultStroke = 2f) {
        shape("m15 18-6-6 6-6", filled = false)
    }
    val Chevron: ImageVector by vector("Chevron", autoMirror = true, defaultStroke = 2f) {
        shape("m9 18 6-6-6-6", filled = false)
    }
    val Close: ImageVector by vector("Close", defaultStroke = 2f) {
        shape("M18 6 6 18", filled = false)
        shape("m6 6 12 12", filled = false)
    }
    val Plus: ImageVector by vector("Plus", defaultStroke = 2f) {
        shape("M5 12h14", filled = false)
        shape("M12 5v14", filled = false)
    }
    val Check: ImageVector by vector("Check", defaultStroke = 2f) {
        shape("M20 6 9 17l-5-5", filled = false)
    }
    val Clock: ImageVector by vector("Clock", defaultStroke = 2f) {
        shape("M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z", filled = false)
        shape("M12 6 12 12 16 14", filled = false)
    }
    val Grid: ImageVector by vector("Grid", defaultStroke = 2f) {
        shape("M12 3v18", filled = false)
        shape("M3 12h18", filled = false)
        shape("M5 3H19Q21 3 21 5V19Q21 21 19 21H5Q3 21 3 19V5Q3 3 5 3Z", filled = false)
    }
    val ArrowDown: ImageVector by vector("ArrowDown", defaultStroke = 2f) {
        shape("M12 5v14", filled = false)
        shape("m19 12-7 7-7-7", filled = false)
    }
    val ArrowUp: ImageVector by vector("ArrowUp", defaultStroke = 2f) {
        shape("m5 12 7-7 7 7", filled = false)
        shape("M12 19V5", filled = false)
    }
    val Circle: ImageVector by vector("Circle", defaultStroke = 2f) {
        shape("M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z", filled = false)
    }
    val Remove: ImageVector by vector("Remove", defaultStroke = 2f) {
        shape("M2 12a10 10 0 1 0 20 0a10 10 0 1 0 -20 0Z", filled = false)
        shape("M8 12h8", filled = false)
    }
    val ExternalLink: ImageVector by vector("ExternalLink", autoMirror = true, defaultStroke = 2f) {
        shape("M15 3h6v6", filled = false)
        shape("M10 14 21 3", filled = false)
        shape("M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6", filled = false)
    }
    val Share: ImageVector by vector("Share", defaultStroke = 1.8f) {
        shape("M8.6 10.6 15.4 6.7M8.6 13.4l6.8 3.9", filled = false)
        shape("M9 12a3 3 0 1 1-6 0 3 3 0 0 1 6 0ZM21 5a3 3 0 1 1-6 0 3 3 0 0 1 6 0ZM21 19a3 3 0 1 1-6 0 3 3 0 0 1 6 0Z",
            filled = false)
    }

    // Tabler
    val Sort: ImageVector by vector("Sort", defaultStroke = 2f) {
        shape("M3 9l4 -4l4 4m-4 -4v14", filled = false)
        shape("M21 15l-4 4l-4 -4m4 4v-14", filled = false)
    }
    val Shuffle: ImageVector by vector("Shuffle", defaultStroke = 2f) {
        shape("M18 4l3 3l-3 3", filled = false)
        shape("M18 20l3 -3l-3 -3", filled = false)
        shape("M3 7h3a5 5 0 0 1 5 5a5 5 0 0 0 5 5h5", filled = false)
        shape("M21 7h-5a4.978 4.978 0 0 0 -3 1m-4 8a4.984 4.984 0 0 1 -3 1h-3", filled = false)
    }
    val Repeat: ImageVector by vector("Repeat", defaultStroke = 2f) {
        shape("M4 12v-3a3 3 0 0 1 3 -3h13m-3 -3l3 3l-3 3", filled = false)
        shape("M20 12v3a3 3 0 0 1 -3 3h-13m3 3l-3 -3l3 -3", filled = false)
    }
    val Headphones: ImageVector by vector("Headphones", defaultStroke = 2f) {
        shape("M4 13m0 2a2 2 0 0 1 2 -2h1a2 2 0 0 1 2 2v3a2 2 0 0 1 -2 2h-1a2 2 0 0 1 -2 -2z", filled = false)
        shape("M15 13m0 2a2 2 0 0 1 2 -2h1a2 2 0 0 1 2 2v3a2 2 0 0 1 -2 2h-1a2 2 0 0 1 -2 -2z", filled = false)
        shape("M4 15v-3a8 8 0 0 1 16 0v3", filled = false)
    }
    val Wave: ImageVector by vector("Wave", defaultStroke = 2f) {
        shape("M21 12h-2c-.894 0 -1.662 -.857 -1.761 -2c-.296 -3.45 -.749 -6 -2.749 -6s-2.5 3.582 -2.5 8s-.5 8 -2.5 8s-2.452 -2.547 -2.749 -6c-.1 -1.147 -.867 -2 -1.763 -2h-2", filled = false)
    }
    val Sparkles: ImageVector by vector("Sparkles", defaultStroke = 2f) {
        shape("M16 18a2 2 0 0 1 2 2a2 2 0 0 1 2 -2a2 2 0 0 1 -2 -2a2 2 0 0 1 -2 2zm0 -12a2 2 0 0 1 2 2a2 2 0 0 1 2 -2a2 2 0 0 1 -2 -2a2 2 0 0 1 -2 2zm-7 12a6 6 0 0 1 6 -6a6 6 0 0 1 -6 -6a6 6 0 0 1 -6 6a6 6 0 0 1 6 6z", filled = false)
    }

    // Phosphor
    val Play: ImageVector by vector("Play", viewport = 256f) {
        shape("M240,128a15.74,15.74,0,0,1-7.6,13.51L88.32,229.65a16,16,0,0,1-16.2.3A15.86,15.86,0,0,1,64,216.13V39.87a15.86,15.86,0,0,1,8.12-13.82,16,16,0,0,1,16.2.3L232.4,114.49A15.74,15.74,0,0,1,240,128Z")
    }
    val Pause: ImageVector by vector("Pause", viewport = 256f) {
        shape("M216,48V208a16,16,0,0,1-16,16H160a16,16,0,0,1-16-16V48a16,16,0,0,1,16-16h40A16,16,0,0,1,216,48ZM96,32H56A16,16,0,0,0,40,48V208a16,16,0,0,0,16,16H96a16,16,0,0,0,16-16V48A16,16,0,0,0,96,32Z")
    }
    val Next: ImageVector by vector("Next", viewport = 256f) {
        shape("M208,40V216a8,8,0,0,1-16,0V146.77L72.43,221.55A15.95,15.95,0,0,1,48,208.12V47.88A15.95,15.95,0,0,1,72.43,34.45L192,109.23V40a8,8,0,0,1,16,0Z")
    }
    val Previous: ImageVector by vector("Previous", viewport = 256f) {
        shape("M208,47.88V208.12a16,16,0,0,1-24.43,13.43L64,146.77V216a8,8,0,0,1-16,0V40a8,8,0,0,1,16,0v69.23L183.57,34.45A15.95,15.95,0,0,1,208,47.88Z")
    }
    val Favorite: ImageVector by vector("Favorite", viewport = 256f) {
        shape("M178,40c-20.65,0-38.73,8.88-50,23.89C116.73,48.88,98.65,40,78,40a62.07,62.07,0,0,0-62,62c0,70,103.79,126.66,108.21,129a8,8,0,0,0,7.58,0C136.21,228.66,240,172,240,102A62.07,62.07,0,0,0,178,40ZM128,214.8C109.74,204.16,32,155.69,32,102A46.06,46.06,0,0,1,78,56c19.45,0,35.78,10.36,42.6,27a8,8,0,0,0,14.8,0c6.82-16.67,23.15-27,42.6-27a46.06,46.06,0,0,1,46,46C224,155.61,146.24,204.15,128,214.8Z")
    }
    val FavoriteFilled: ImageVector by vector("FavoriteFilled", viewport = 256f) {
        shape("M240,102c0,70-103.79,126.66-108.21,129a8,8,0,0,1-7.58,0C119.79,228.66,16,172,16,102A62.07,62.07,0,0,1,78,40c20.65,0,38.73,8.88,50,23.89C139.27,48.88,157.35,40,178,40A62.07,62.07,0,0,1,240,102Z")
    }

    // Iconoir
    val Music: ImageVector by vector("Music", defaultStroke = 1.5f) {
        shape("M20 14V3L9 5V16", filled = false)
        shape("M17 19H18C19.1046 19 20 18.1046 20 17V14H17C15.8954 14 15 14.8954 15 16V17C15 18.1046 15.8954 19 17 19Z", filled = false)
        shape("M6 21H7C8.10457 21 9 20.1046 9 19V16H6C4.89543 16 4 16.8954 4 18V19C4 20.1046 4.89543 21 6 21Z", filled = false)
    }
    val Lyrics: ImageVector by vector("Lyrics", autoMirror = true, defaultStroke = 1.5f) {
        shape("M3 10L17 10", filled = false)
        shape("M3 6H21", filled = false)
        shape("M3 18L17 18", filled = false)
        shape("M3 14H21", filled = false)
    }

    // Remix
    val Queue: ImageVector by vector("Queue", autoMirror = true) {
        shape("M2 18H12V20H2V18ZM2 11H16V13H2V11ZM2 4H22V6H2V4ZM19 15.1707V9H24V11H21V18C21 19.6569 19.6569 21 18 21C16.3431 21 15 19.6569 15 18C15 16.3431 16.3431 15 18 15C18.3506 15 18.6872 15.0602 19 15.1707ZM18 19C18.5523 19 19 18.5523 19 18C19 17.4477 18.5523 17 18 17C17.4477 17 17 17.4477 17 18C17 18.5523 17.4477 19 18 19Z")
    }
    val AddToQueue: ImageVector by vector("AddToQueue", autoMirror = true) {
        shape("M2 18H12V20H2V18ZM2 11H22V13H2V11ZM2 4H22V6H2V4ZM18 18V15H20V18H23V20H20V23H18V20H15V18H18Z")
    }
    val PlaylistPlay: ImageVector by vector("PlaylistPlay", autoMirror = true) {
        shape("M22 18V20H2V18H22ZM2 3.5L10 8.5L2 13.5V3.5ZM22 11V13H12V11H22ZM4 7.1085V9.8915L6.22641 8.5L4 7.1085ZM22 4V6H12V4H22Z")
    }

    // Fluent
    val FolderOpen: ImageVector by vector("FolderOpen") {
        shape("M3.50014 6.25C3.50014 5.2835 4.28364 4.5 5.25014 4.5H8.12882C8.32773 4.5 8.5185 4.57902 8.65915 4.71967L10.7198 6.78033C10.8605 6.92098 11.0512 7 11.2501 7H16.7501C17.7166 7 18.5001 7.7835 18.5001 8.75C18.5001 8.83602 18.5146 8.91866 18.5413 8.99561L8.71867 8.99561C7.37893 8.99561 6.14095 9.71035 5.47108 10.8706L3.50014 14.2844V6.25ZM2.00036 17.7883C2.02089 19.5656 3.468 21 5.25014 21H11.0001C11.0292 21 11.058 20.9983 11.0862 20.9951H16.2812C17.6209 20.9951 18.8589 20.2804 19.5288 19.1201L22.5596 13.8706C23.7748 11.7657 22.3337 9.14964 19.9567 9.00214C19.9848 8.92334 20.0001 8.83846 20.0001 8.75C20.0001 6.95507 18.5451 5.5 16.7501 5.5H11.5608L9.71981 3.65901C9.29786 3.23705 8.72556 3 8.12882 3H5.25014C3.45522 3 2.00014 4.45507 2.00014 6.25V17.71C1.9999 17.7362 1.99997 17.7623 2.00036 17.7883ZM8.71867 10.4956L19.745 10.4956C21.0921 10.4956 21.9341 11.9539 21.2605 13.1206L18.2297 18.3701C17.8278 19.0663 17.085 19.4951 16.2812 19.4951H5.25485C3.9077 19.4951 3.06573 18.0368 3.7393 16.8701L6.77011 11.6206C7.17204 10.9245 7.91482 10.4956 8.71867 10.4956Z")
    }
    val Delete: ImageVector by vector("Delete") {
        shape("M10 5H14C14 3.89543 13.1046 3 12 3C10.8954 3 10 3.89543 10 5ZM8.5 5C8.5 3.067 10.067 1.5 12 1.5C13.933 1.5 15.5 3.067 15.5 5H21.25C21.6642 5 22 5.33579 22 5.75C22 6.16421 21.6642 6.5 21.25 6.5H19.9309L18.7589 18.6112C18.5729 20.5334 16.9575 22 15.0263 22H8.97369C7.04254 22 5.42715 20.5334 5.24113 18.6112L4.06908 6.5H2.75C2.33579 6.5 2 6.16421 2 5.75C2 5.33579 2.33579 5 2.75 5H8.5ZM10.5 9.75C10.5 9.33579 10.1642 9 9.75 9C9.33579 9 9 9.33579 9 9.75V17.25C9 17.6642 9.33579 18 9.75 18C10.1642 18 10.5 17.6642 10.5 17.25V9.75ZM14.25 9C14.6642 9 15 9.33579 15 9.75V17.25C15 17.6642 14.6642 18 14.25 18C13.8358 18 13.5 17.6642 13.5 17.25V9.75C13.5 9.33579 13.8358 9 14.25 9ZM6.73416 18.4667C6.84577 19.62 7.815 20.5 8.97369 20.5H15.0263C16.185 20.5 17.1542 19.62 17.2658 18.4667L18.4239 6.5H5.57608L6.73416 18.4667Z")
    }
    val Edit: ImageVector by vector("Edit") {
        shape("M20.9519 3.0481C19.5543 1.65058 17.2885 1.65064 15.8911 3.04825L3.94103 14.9997C3.5347 15.4061 3.2491 15.9172 3.116 16.4762L2.02041 21.0777C1.96009 21.3311 2.03552 21.5976 2.21968 21.7817C2.40385 21.9659 2.67037 22.0413 2.92373 21.981L7.52498 20.8855C8.08418 20.7523 8.59546 20.4666 9.00191 20.0601L20.952 8.10861C22.3493 6.71112 22.3493 4.4455 20.9519 3.0481ZM16.9518 4.10884C17.7634 3.29709 19.0795 3.29705 19.8912 4.10876C20.7028 4.9204 20.7029 6.23632 19.8913 7.04801L19 7.93946L16.0606 5.00012L16.9518 4.10884ZM15 6.06084L17.9394 9.00018L7.94119 18.9995C7.73104 19.2097 7.46668 19.3574 7.17755 19.4263L3.76191 20.2395L4.57521 16.8237C4.64402 16.5346 4.79168 16.2704 5.00175 16.0603L15 6.06084Z")
    }
    val Camera: ImageVector by vector("Camera") {
        shape("M13.9247 2.50391C14.7225 2.50391 15.4607 2.92638 15.8647 3.61428L16.6793 5.00086H18.75C20.5449 5.00086 22 6.45593 22 8.25086V17.7509C22 19.5458 20.5449 21.0009 18.75 21.0009H5.25C3.45507 21.0009 2 19.5458 2 17.7509V8.25086C2 6.45593 3.45507 5.00086 5.25 5.00086H7.33042L8.205 3.57656C8.61425 2.91006 9.34026 2.50391 10.1224 2.50391H13.9247ZM13.9247 4.00391H10.1224C9.89892 4.00391 9.6892 4.10337 9.54793 4.2717L9.48325 4.36146L8.38913 6.14331C8.25271 6.36547 8.01071 6.50086 7.75 6.50086H5.25C4.2835 6.50086 3.5 7.28436 3.5 8.25086V17.7509C3.5 18.7174 4.2835 19.5009 5.25 19.5009H18.75C19.7165 19.5009 20.5 18.7174 20.5 17.7509V8.25086C20.5 7.28436 19.7165 6.50086 18.75 6.50086H16.25C15.9841 6.50086 15.738 6.36003 15.6033 6.13073L14.5714 4.37403C14.4367 4.14473 14.1906 4.00391 13.9247 4.00391ZM12 8.00086C14.4853 8.00086 16.5 10.0156 16.5 12.5009C16.5 14.9861 14.4853 17.0009 12 17.0009C9.51472 17.0009 7.5 14.9861 7.5 12.5009C7.5 10.0156 9.51472 8.00086 12 8.00086ZM12 9.50086C10.3431 9.50086 9 10.844 9 12.5009C9 14.1577 10.3431 15.5009 12 15.5009C13.6569 15.5009 15 14.1577 15 12.5009C15 10.844 13.6569 9.50086 12 9.50086Z")
    }
    val Export: ImageVector by vector("Export") {
        shape("M18.2498 20.5009C18.664 20.5008 19 20.8365 19 21.2507C19 21.6649 18.6644 22.0008 18.2502 22.0009L5.25022 22.0047C4.836 22.0048 4.5 21.6691 4.5 21.2549C4.5 20.8407 4.83557 20.5048 5.24978 20.5047L18.2498 20.5009ZM11.6482 2.01271L11.75 2.00586C12.1297 2.00586 12.4435 2.28801 12.4932 2.65409L12.5 2.75586L12.499 16.4409L16.2208 12.7205C16.4871 12.4543 16.9038 12.4301 17.1974 12.648L17.2815 12.7206C17.5477 12.9869 17.5719 13.4036 17.354 13.6972L17.2814 13.7813L12.2837 18.7779C12.0176 19.044 11.6012 19.0683 11.3076 18.8507L11.2235 18.7782L6.22003 13.7816C5.92694 13.4889 5.92661 13.014 6.21931 12.7209C6.48539 12.4545 6.90204 12.43 7.1958 12.6477L7.27997 12.7202L10.999 16.4339L11 2.75586C11 2.37616 11.2822 2.06237 11.6482 2.01271L11.75 2.00586L11.6482 2.01271Z")
    }

    // Heroicons
    val More: ImageVector by vector("More", defaultStroke = 1.5f) {
        shape("M6.75 12a.75.75 0 1 1-1.5 0 .75.75 0 0 1 1.5 0ZM12.75 12a.75.75 0 1 1-1.5 0 .75.75 0 0 1 1.5 0ZM18.75 12a.75.75 0 1 1-1.5 0 .75.75 0 0 1 1.5 0Z", filled = false)
    }
    val MoreVertical: ImageVector by vector("MoreVertical", defaultStroke = 1.5f) {
        shape("M12 6.75a.75.75 0 1 1 0-1.5.75.75 0 0 1 0 1.5ZM12 12.75a.75.75 0 1 1 0-1.5.75.75 0 0 1 0 1.5ZM12 18.75a.75.75 0 1 1 0-1.5.75.75 0 0 1 0 1.5Z", filled = false)
    }
    val CheckCircle: ImageVector by vector("CheckCircle", defaultStroke = 1.5f) {
        shape("M9 12.75 11.25 15 15 9.75M21 12a9 9 0 1 1-18 0 9 9 0 0 1 18 0Z", filled = false)
    }

    // MaterialSymbols
    val Settings: ImageVector by vector("Settings", viewport = 960f, translateY = 960f) {
        shape("M433-80q-27 0-46.5-18T363-142l-9-66q-13-5-24.5-12T307-235l-62 26q-25 11-50 2t-39-32l-47-82q-14-23-8-49t27-43l53-40q-1-7-1-13.5v-27q0-6.5 1-13.5l-53-40q-21-17-27-43t8-49l47-82q14-23 39-32t50 2l62 26q11-8 23-15t24-12l9-66q4-26 23.5-44t46.5-18h94q27 0 46.5 18t23.5 44l9 66q13 5 24.5 12t22.5 15l62-26q25-11 50-2t39 32l47 82q14 23 8 49t-27 43l-53 40q1 7 1 13.5v27q0 6.5-2 13.5l53 40q21 17 27 43t-8 49l-48 82q-14 23-39 32t-50-2l-60-26q-11 8-23 15t-24 12l-9 66q-4 26-23.5 44T527-80h-94Zm7-80h79l14-106q31-8 57.5-23.5T639-327l99 41 39-68-86-65q5-14 7-29.5t2-31.5q0-16-2-31.5t-7-29.5l86-65-39-68-99 42q-22-23-48.5-38.5T533-694l-13-106h-79l-14 106q-31 8-57.5 23.5T321-633l-99-41-39 68 86 64q-5 15-7 30t-2 32q0 16 2 31t7 30l-86 65 39 68 99-42q22 23 48.5 38.5T427-266l13 106Zm42-180q58 0 99-41t41-99q0-58-41-99t-99-41q-59 0-99.5 41T342-480q0 58 40.5 99t99.5 41Zm-2-140Z")
    }
    val Person: ImageVector by vector("Person", viewport = 960f, translateY = 960f) {
        shape("M480-480q-66 0-113-47t-47-113q0-66 47-113t113-47q66 0 113 47t47 113q0 66-47 113t-113 47ZM160-240v-32q0-34 17.5-62.5T224-378q62-31 126-46.5T480-440q66 0 130 15.5T736-378q29 15 46.5 43.5T800-272v32q0 33-23.5 56.5T720-160H240q-33 0-56.5-23.5T160-240Zm80 0h480v-32q0-11-5.5-20T700-306q-54-27-109-40.5T480-360q-56 0-111 13.5T260-306q-9 5-14.5 14t-5.5 20v32Zm240-320q33 0 56.5-23.5T560-640q0-33-23.5-56.5T480-720q-33 0-56.5 23.5T400-640q0 33 23.5 56.5T480-560Zm0-80Zm0 400Z")
    }
    val Download: ImageVector by vector("Download", viewport = 960f, translateY = 960f) {
        shape("M480-337q-8 0-15-2.5t-13-8.5L308-492q-12-12-11.5-28t11.5-28q12-12 28.5-12.5T365-549l75 75v-286q0-17 11.5-28.5T480-800q17 0 28.5 11.5T520-760v286l75-75q12-12 28.5-11.5T652-548q11 12 11.5 28T652-492L508-348q-6 6-13 8.5t-15 2.5ZM240-160q-33 0-56.5-23.5T160-240v-80q0-17 11.5-28.5T200-360q17 0 28.5 11.5T240-320v80h480v-80q0-17 11.5-28.5T760-360q17 0 28.5 11.5T800-320v80q0 33-23.5 56.5T720-160H240Z")
    }
    val Refresh: ImageVector by vector("Refresh", viewport = 960f, translateY = 960f) {
        shape("M480-160q-134 0-227-93t-93-227q0-134 93-227t227-93q69 0 132 28.5T720-690v-70q0-17 11.5-28.5T760-800q17 0 28.5 11.5T800-760v200q0 17-11.5 28.5T760-520H560q-17 0-28.5-11.5T520-560q0-17 11.5-28.5T560-600h128q-32-56-87.5-88T480-720q-100 0-170 70t-70 170q0 100 70 170t170 70q68 0 124.5-34.5T692-367q8-14 22.5-19.5t29.5-.5q16 5 23 21t-1 30q-41 80-117 128t-169 48Z")
    }
    val Show: ImageVector by vector("Show", viewport = 960f, translateY = 960f) {
        shape("M480-320q75 0 127.5-52.5T660-500q0-75-52.5-127.5T480-680q-75 0-127.5 52.5T300-500q0 75 52.5 127.5T480-320Zm0-72q-45 0-76.5-31.5T372-500q0-45 31.5-76.5T480-608q45 0 76.5 31.5T588-500q0 45-31.5 76.5T480-392Zm0 192q-134 0-244.5-72T61-462q-5-9-7.5-18.5T51-500q0-10 2.5-19.5T61-538q64-118 174.5-190T480-800q134 0 244.5 72T899-538q5 9 7.5 18.5T909-500q0 10-2.5 19.5T899-462q-64 118-174.5 190T480-200Zm0-300Zm0 220q113 0 207.5-59.5T832-500q-50-101-144.5-160.5T480-720q-113 0-207.5 59.5T128-500q50 101 144.5 160.5T480-280Z")
    }
    val Hide: ImageVector by vector("Hide", viewport = 960f, translateY = 960f) {
        shape("M607-627q29 29 42.5 66t9.5 76q0 15-11 25.5T622-449q-15 0-25.5-10.5T586-485q5-26-3-50t-25-41q-17-17-41-26t-51-4q-15 0-25.5-11T430-643q0-15 10.5-25.5T466-679q38-4 75 9.5t66 42.5Zm-127-93q-19 0-37 1.5t-36 5.5q-17 3-30.5-5T358-742q-5-16 3.5-31t24.5-18q23-5 46.5-7t47.5-2q137 0 250.5 72T904-534q4 8 6 16.5t2 17.5q0 9-1.5 17.5T905-466q-18 40-44.5 75T802-327q-12 11-28 9t-26-16q-10-14-8.5-30.5T753-392q24-23 44-50t35-58q-50-101-144.5-160.5T480-720Zm0 520q-134 0-245-72.5T60-463q-5-8-7.5-17.5T50-500q0-10 2-19t7-18q20-40 46.5-76.5T166-680l-83-84q-11-12-10.5-28.5T84-820q11-11 28-11t28 11l680 680q11 11 11.5 27.5T820-84q-11 11-28 11t-28-11L624-222q-35 11-71 16.5t-73 5.5ZM222-624q-29 26-53 57t-41 67q50 101 144.5 160.5T480-280q20 0 39-2.5t39-5.5l-36-38q-11 3-21 4.5t-21 1.5q-75 0-127.5-52.5T300-500q0-11 1.5-21t4.5-21l-84-82Zm319 93Zm-151 75Z")
    }
    val PlayCircle: ImageVector by vector("PlayCircle", viewport = 960f, translateY = 960f) {
        shape("m426-330 195-125q14-9 14-25t-14-25L426-630q-15-10-30.5-1.5T380-605v250q0 18 15.5 26.5T426-330Zm54 250q-83 0-156-31.5T197-197q-54-54-85.5-127T80-480q0-83 31.5-156T197-763q54-54 127-85.5T480-880q83 0 156 31.5T763-763q54 54 85.5 127T880-480q0 83-31.5 156T763-197q-54 54-127 85.5T480-80Zm0-80q134 0 227-93t93-227q0-134-93-227t-227-93q-134 0-227 93t-93 227q0 134 93 227t227 93Zm0-320Z")
    }
    val Restore: ImageVector by vector("Restore", viewport = 960f, translateY = 960f) {
        shape("M480-120q-126 0-223-76.5T131-392q-4-15 6-27.5t27-14.5q16-2 29 6t18 24q24 90 99 147t170 57q117 0 198.5-81.5T760-480q0-117-81.5-198.5T480-760q-69 0-129 32t-101 88h70q17 0 28.5 11.5T360-600q0 17-11.5 28.5T320-560H160q-17 0-28.5-11.5T120-600v-160q0-17 11.5-28.5T160-800q17 0 28.5 11.5T200-760v54q51-64 124.5-99T480-840q75 0 140.5 28.5t114 77q48.5 48.5 77 114T840-480q0 75-28.5 140.5t-77 114q-48.5 48.5-114 77T480-120Zm40-376 100 100q11 11 11 28t-11 28q-11 11-28 11t-28-11L452-452q-6-6-9-13.5t-3-15.5v-159q0-17 11.5-28.5T480-680q17 0 28.5 11.5T520-640v144Z")
    }
    val Expand: ImageVector by vector("Expand", viewport = 960f, translateY = 960f) {
        shape("M480-362q-8 0-15-2.5t-13-8.5L268-557q-11-11-11-28t11-28q11-11 28-11t28 11l156 156 156-156q11-11 28-11t28 11q11 11 11 28t-11 28L508-373q-6 6-13 8.5t-15 2.5Z")
    }
    val Equalizer: ImageVector by vector("Equalizer", viewport = 960f, translateY = 960f) {
        shape("M280-280v-400q0-17 11.5-28.5T320-720q17 0 28.5 11.5T360-680v400q0 17-11.5 28.5T320-240q-17 0-28.5-11.5T280-280Zm160 160v-720q0-17 11.5-28.5T480-880q17 0 28.5 11.5T520-840v720q0 17-11.5 28.5T480-80q-17 0-28.5-11.5T440-120ZM120-440v-80q0-17 11.5-28.5T160-560q17 0 28.5 11.5T200-520v80q0 17-11.5 28.5T160-400q-17 0-28.5-11.5T120-440Zm480 160v-400q0-17 11.5-28.5T640-720q17 0 28.5 11.5T680-680v400q0 17-11.5 28.5T640-240q-17 0-28.5-11.5T600-280Zm160-160v-80q0-17 11.5-28.5T800-560q17 0 28.5 11.5T840-520v80q0 17-11.5 28.5T800-400q-17 0-28.5-11.5T760-440Z")
    }
    val MusicLibrary: ImageVector by vector("MusicLibrary", viewport = 960f, translateY = 960f) {
        shape("M500-360q42 0 71-29t29-71v-220h80q17 0 28.5-11.5T720-720q0-17-11.5-28.5T680-760h-80q-17 0-28.5 11.5T560-720v180q-13-10-28-15t-32-5q-42 0-71 29t-29 71q0 42 29 71t71 29ZM320-240q-33 0-56.5-23.5T240-320v-480q0-33 23.5-56.5T320-880h480q33 0 56.5 23.5T880-800v480q0 33-23.5 56.5T800-240H320Zm0-80h480v-480H320v480ZM160-80q-33 0-56.5-23.5T80-160v-520q0-17 11.5-28.5T120-720q17 0 28.5 11.5T160-680v520h520q17 0 28.5 11.5T720-120q0 17-11.5 28.5T680-80H160Zm160-720v480-480Z")
    }

    // Inlined Material Symbols/Icons (replaces material-icons-extended for the 13 icons used)
    val NightsStay: ImageVector by materialVector("NightsStay") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(19.78f, 17.51f)
            curveToRelative(-2.47f, 0f, -6.57f, -1.33f, -8.68f, -5.43f)
            curveTo(8.77f, 7.57f, 10.6f, 3.6f, 11.63f, 2.01f)
            curveTo(6.27f, 2.2f, 1.98f, 6.59f, 1.98f, 12.0f)
            curveToRelative(0f, 0.14f, 0.02f, 0.28f, 0.02f, 0.42f)
            curveTo(2.61f, 12.16f, 3.28f, 12.0f, 3.98f, 12.0f)
            curveToRelative(0f, 0f, 0f, 0f, 0f, 0f)
            curveToRelative(0f, -3.09f, 1.73f, -5.77f, 4.3f, -7.1f)
            curveTo(7.78f, 7.09f, 7.74f, 9.94f, 9.32f, 13.0f)
            curveToRelative(1.57f, 3.04f, 4.18f, 4.95f, 6.8f, 5.86f)
            curveToRelative(-1.23f, 0.74f, -2.65f, 1.15f, -4.13f, 1.15f)
            curveToRelative(-0.5f, 0f, -1.0f, -0.05f, -1.48f, -0.14f)
            curveToRelative(-0.37f, 0.7f, -0.94f, 1.27f, -1.64f, 1.64f)
            curveToRelative(0.98f, 0.32f, 2.03f, 0.5f, 3.11f, 0.5f)
            curveToRelative(3.5f, 0f, 6.58f, -1.8f, 8.37f, -4.52f)
            curveTo(20.18f, 17.5f, 19.98f, 17.51f, 19.78f, 17.51f)
            close()
        }
        path(fill = SolidColor(Color.Black)) {
            moveTo(7.0f, 16.0f)
            lineToRelative(-0.18f, 0f)
            curveTo(6.4f, 14.84f, 5.3f, 14.0f, 4.0f, 14.0f)
            curveToRelative(-1.66f, 0f, -3.0f, 1.34f, -3.0f, 3.0f)
            reflectiveCurveToRelative(1.34f, 3.0f, 3.0f, 3.0f)
            curveToRelative(0.62f, 0f, 2.49f, 0f, 3.0f, 0f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f)
            curveTo(9.0f, 16.9f, 8.1f, 16.0f, 7.0f, 16.0f)
            close()
        }
    }
    val RepeatOne: ImageVector by materialVector("RepeatOne") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(7.0f, 7.0f)
            horizontalLineToRelative(10.0f)
            verticalLineToRelative(1.79f)
            curveToRelative(0f, 0.45f, 0.54f, 0.67f, 0.85f, 0.35f)
            lineToRelative(2.79f, -2.79f)
            curveToRelative(0.2f, -0.2f, 0.2f, -0.51f, 0f, -0.71f)
            lineToRelative(-2.79f, -2.79f)
            curveToRelative(-0.31f, -0.31f, -0.85f, -0.09f, -0.85f, 0.36f)
            lineTo(17.0f, 5.0f)
            lineTo(6.0f, 5.0f)
            curveToRelative(-0.55f, 0f, -1.0f, 0.45f, -1.0f, 1f)
            verticalLineToRelative(4.0f)
            curveToRelative(0f, 0.55f, 0.45f, 1f, 1f, 1f)
            reflectiveCurveToRelative(1f, -0.45f, 1f, -1.0f)
            lineTo(7.0f, 7.0f)
            close()
            moveTo(17.0f, 17.0f)
            lineTo(7.0f, 17.0f)
            verticalLineToRelative(-1.79f)
            curveToRelative(0f, -0.45f, -0.54f, -0.67f, -0.85f, -0.35f)
            lineToRelative(-2.79f, 2.79f)
            curveToRelative(-0.2f, 0.2f, -0.2f, 0.51f, 0f, 0.71f)
            lineToRelative(2.79f, 2.79f)
            curveToRelative(0.31f, 0.31f, 0.85f, 0.09f, 0.85f, -0.36f)
            lineTo(7.0f, 19.0f)
            horizontalLineToRelative(11.0f)
            curveToRelative(0.55f, 0f, 1f, -0.45f, 1f, -1.0f)
            verticalLineToRelative(-4.0f)
            curveToRelative(0f, -0.55f, -0.45f, -1.0f, -1.0f, -1.0f)
            reflectiveCurveToRelative(-1.0f, 0.45f, -1.0f, 1f)
            verticalLineToRelative(3.0f)
            close()
            moveTo(13.0f, 14.25f)
            lineTo(13.0f, 9.81f)
            curveToRelative(0f, -0.45f, -0.36f, -0.81f, -0.81f, -0.81f)
            curveToRelative(-0.13f, 0f, -0.25f, 0.03f, -0.36f, 0.09f)
            lineToRelative(-1.49f, 0.74f)
            curveToRelative(-0.21f, 0.1f, -0.34f, 0.32f, -0.34f, 0.55f)
            curveToRelative(0f, 0.34f, 0.28f, 0.62f, 0.62f, 0.62f)
            horizontalLineToRelative(0.88f)
            verticalLineToRelative(3.25f)
            curveToRelative(0f, 0.41f, 0.34f, 0.75f, 0.75f, 0.75f)
            reflectiveCurveToRelative(0.75f, -0.34f, 0.75f, -0.75f)
            close()
        }
    }
    val TouchApp: ImageVector by materialVector("TouchApp") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(18.19f, 12.44f)
            lineToRelative(-3.24f, -1.62f)
            curveToRelative(1.29f, -1.0f, 2.12f, -2.56f, 2.12f, -4.32f)
            curveToRelative(0f, -3.03f, -2.47f, -5.5f, -5.5f, -5.5f)
            reflectiveCurveToRelative(-5.5f, 2.47f, -5.5f, 5.5f)
            curveToRelative(0f, 2.13f, 1.22f, 3.98f, 3.0f, 4.89f)
            verticalLineToRelative(3.26f)
            curveToRelative(-2.15f, -0.46f, -2.02f, -0.44f, -2.26f, -0.44f)
            curveToRelative(-0.53f, 0f, -1.03f, 0.21f, -1.41f, 0.59f)
            lineTo(4.0f, 16.22f)
            lineToRelative(5.09f, 5.09f)
            curveTo(9.52f, 21.75f, 10.12f, 22.0f, 10.74f, 22.0f)
            horizontalLineToRelative(6.3f)
            curveToRelative(0.98f, 0f, 1.81f, -0.7f, 1.97f, -1.67f)
            lineToRelative(0.8f, -4.71f)
            curveTo(20.03f, 14.32f, 19.38f, 13.04f, 18.19f, 12.44f)
            close()
            moveTo(17.84f, 15.29f)
            lineTo(17.04f, 20.0f)
            horizontalLineToRelative(-6.3f)
            curveToRelative(-0.09f, 0f, -0.17f, -0.04f, -0.24f, -0.1f)
            lineToRelative(-3.68f, -3.68f)
            lineToRelative(4.25f, 0.89f)
            verticalLineTo(6.5f)
            curveToRelative(0f, -0.28f, 0.22f, -0.5f, 0.5f, -0.5f)
            curveToRelative(0.28f, 0f, 0.5f, 0.22f, 0.5f, 0.5f)
            verticalLineToRelative(6.0f)
            horizontalLineToRelative(1.76f)
            lineToRelative(3.46f, 1.73f)
            curveTo(17.69f, 14.43f, 17.91f, 14.86f, 17.84f, 15.29f)
            close()
            moveTo(8.07f, 6.5f)
            curveToRelative(0f, -1.93f, 1.57f, -3.5f, 3.5f, -3.5f)
            reflectiveCurveToRelative(3.5f, 1.57f, 3.5f, 3.5f)
            curveToRelative(0f, 0.95f, -0.38f, 1.81f, -1.0f, 2.44f)
            verticalLineTo(6.5f)
            curveToRelative(0f, -1.38f, -1.12f, -2.5f, -2.5f, -2.5f)
            curveToRelative(-1.38f, 0f, -2.5f, 1.12f, -2.5f, 2.5f)
            verticalLineToRelative(2.44f)
            curveTo(8.45f, 8.31f, 8.07f, 7.45f, 8.07f, 6.5f)
            close()
        }
    }
    val ShowChart: ImageVector by materialVector("ShowChart", autoMirror = true) {
        path(fill = SolidColor(Color.Black)) {
            moveTo(3.5f, 18.49f)
            lineToRelative(6.0f, -6.01f)
            lineToRelative(4.0f, 4.0f)
            lineTo(22.0f, 6.92f)
            lineToRelative(-1.41f, -1.41f)
            lineToRelative(-7.09f, 7.97f)
            lineToRelative(-4.0f, -4.0f)
            lineTo(2f, 16.99f)
            lineToRelative(1.5f, 1.5f)
            close()
        }
    }
    val VolumeUp: ImageVector by materialVector("VolumeUp", autoMirror = true) {
        path(fill = SolidColor(Color.Black)) {
            moveTo(3.0f, 9.0f)
            verticalLineToRelative(6.0f)
            horizontalLineToRelative(4.0f)
            lineToRelative(5.0f, 5.0f)
            lineTo(12.0f, 4.0f)
            lineTo(7.0f, 9.0f)
            lineTo(3.0f, 9.0f)
            close()
            moveTo(10.0f, 8.83f)
            verticalLineToRelative(6.34f)
            lineTo(7.83f, 13.0f)
            lineTo(5.0f, 13.0f)
            verticalLineToRelative(-2.0f)
            horizontalLineToRelative(2.83f)
            lineTo(10.0f, 8.83f)
            close()
            moveTo(16.5f, 12.0f)
            curveToRelative(0f, -1.77f, -1.02f, -3.29f, -2.5f, -4.03f)
            verticalLineToRelative(8.05f)
            curveToRelative(1.48f, -0.73f, 2.5f, -2.25f, 2.5f, -4.02f)
            close()
            moveTo(14.0f, 3.23f)
            verticalLineToRelative(2.06f)
            curveToRelative(2.89f, 0.86f, 5.0f, 3.54f, 5.0f, 6.71f)
            reflectiveCurveToRelative(-2.11f, 5.85f, -5.0f, 6.71f)
            verticalLineToRelative(2.06f)
            curveToRelative(4.01f, -0.91f, 7.0f, -4.49f, 7.0f, -8.77f)
            curveToRelative(0f, -4.28f, -2.99f, -7.86f, -7.0f, -8.77f)
            close()
        }
    }
    val GraphicEq: ImageVector by materialVector("GraphicEq") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(7.0f, 18.0f)
            horizontalLineToRelative(2f)
            lineTo(9.0f, 6.0f)
            lineTo(7.0f, 6.0f)
            verticalLineToRelative(12.0f)
            close()
            moveTo(11.0f, 22.0f)
            horizontalLineToRelative(2f)
            lineTo(13.0f, 2f)
            horizontalLineToRelative(-2.0f)
            verticalLineToRelative(20.0f)
            close()
            moveTo(3.0f, 14.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(-4.0f)
            lineTo(3.0f, 10.0f)
            verticalLineToRelative(4.0f)
            close()
            moveTo(15.0f, 18.0f)
            horizontalLineToRelative(2f)
            lineTo(17.0f, 6.0f)
            horizontalLineToRelative(-2.0f)
            verticalLineToRelative(12.0f)
            close()
            moveTo(19.0f, 10.0f)
            verticalLineToRelative(4.0f)
            horizontalLineToRelative(2f)
            verticalLineToRelative(-4.0f)
            horizontalLineToRelative(-2.0f)
            close()
        }
    }
    val Translate: ImageVector by materialVector("Translate") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12.87f, 15.07f)
            lineToRelative(-2.54f, -2.51f)
            lineToRelative(0.03f, -0.03f)
            curveToRelative(1.74f, -1.94f, 2.98f, -4.17f, 3.71f, -6.53f)
            lineTo(17.0f, 6.0f)
            lineTo(17.0f, 4.0f)
            horizontalLineToRelative(-7.0f)
            lineTo(10.0f, 2f)
            lineTo(8.0f, 2f)
            verticalLineToRelative(2f)
            lineTo(1f, 4.0f)
            verticalLineToRelative(1.99f)
            horizontalLineToRelative(11.17f)
            curveTo(11.5f, 7.92f, 10.44f, 9.75f, 9.0f, 11.35f)
            curveTo(8.07f, 10.32f, 7.3f, 9.19f, 6.69f, 8.0f)
            horizontalLineToRelative(-2.0f)
            curveToRelative(0.73f, 1.63f, 1.73f, 3.17f, 2.98f, 4.56f)
            lineToRelative(-5.09f, 5.02f)
            lineTo(4.0f, 19.0f)
            lineToRelative(5.0f, -5.0f)
            lineToRelative(3.11f, 3.11f)
            lineToRelative(0.76f, -2.04f)
            close()
            moveTo(18.5f, 10.0f)
            horizontalLineToRelative(-2.0f)
            lineTo(12.0f, 22.0f)
            horizontalLineToRelative(2f)
            lineToRelative(1.12f, -3.0f)
            horizontalLineToRelative(4.75f)
            lineTo(21.0f, 22.0f)
            horizontalLineToRelative(2f)
            lineToRelative(-4.5f, -12.0f)
            close()
            moveTo(15.88f, 17.0f)
            lineToRelative(1.62f, -4.33f)
            lineTo(19.12f, 17.0f)
            horizontalLineToRelative(-3.24f)
            close()
        }
    }
    val Waves: ImageVector by materialVector("Waves") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(17.0f, 16.99f)
            curveToRelative(-1.35f, 0f, -2.2f, 0.42f, -2.95f, 0.8f)
            curveToRelative(-0.65f, 0.33f, -1.18f, 0.6f, -2.05f, 0.6f)
            curveToRelative(-0.9f, 0f, -1.4f, -0.25f, -2.05f, -0.6f)
            curveToRelative(-0.75f, -0.38f, -1.57f, -0.8f, -2.95f, -0.8f)
            reflectiveCurveToRelative(-2.2f, 0.42f, -2.95f, 0.8f)
            curveToRelative(-0.65f, 0.33f, -1.17f, 0.6f, -2.05f, 0.6f)
            verticalLineToRelative(1.95f)
            curveToRelative(1.35f, 0f, 2.2f, -0.42f, 2.95f, -0.8f)
            curveToRelative(0.65f, -0.33f, 1.17f, -0.6f, 2.05f, -0.6f)
            reflectiveCurveToRelative(1.4f, 0.25f, 2.05f, 0.6f)
            curveToRelative(0.75f, 0.38f, 1.57f, 0.8f, 2.95f, 0.8f)
            reflectiveCurveToRelative(2.2f, -0.42f, 2.95f, -0.8f)
            curveToRelative(0.65f, -0.33f, 1.18f, -0.6f, 2.05f, -0.6f)
            curveToRelative(0.9f, 0f, 1.4f, 0.25f, 2.05f, 0.6f)
            curveToRelative(0.75f, 0.38f, 1.58f, 0.8f, 2.95f, 0.8f)
            verticalLineToRelative(-1.95f)
            curveToRelative(-0.9f, 0f, -1.4f, -0.25f, -2.05f, -0.6f)
            curveToRelative(-0.75f, -0.38f, -1.6f, -0.8f, -2.95f, -0.8f)
            close()
            moveTo(17.0f, 12.54f)
            curveToRelative(-1.35f, 0f, -2.2f, 0.43f, -2.95f, 0.8f)
            curveToRelative(-0.65f, 0.32f, -1.18f, 0.6f, -2.05f, 0.6f)
            curveToRelative(-0.9f, 0f, -1.4f, -0.25f, -2.05f, -0.6f)
            curveToRelative(-0.75f, -0.38f, -1.57f, -0.8f, -2.95f, -0.8f)
            reflectiveCurveToRelative(-2.2f, 0.43f, -2.95f, 0.8f)
            curveToRelative(-0.65f, 0.32f, -1.17f, 0.6f, -2.05f, 0.6f)
            verticalLineToRelative(1.95f)
            curveToRelative(1.35f, 0f, 2.2f, -0.43f, 2.95f, -0.8f)
            curveToRelative(0.65f, -0.35f, 1.15f, -0.6f, 2.05f, -0.6f)
            reflectiveCurveToRelative(1.4f, 0.25f, 2.05f, 0.6f)
            curveToRelative(0.75f, 0.38f, 1.57f, 0.8f, 2.95f, 0.8f)
            reflectiveCurveToRelative(2.2f, -0.43f, 2.95f, -0.8f)
            curveToRelative(0.65f, -0.35f, 1.15f, -0.6f, 2.05f, -0.6f)
            reflectiveCurveToRelative(1.4f, 0.25f, 2.05f, 0.6f)
            curveToRelative(0.75f, 0.38f, 1.58f, 0.8f, 2.95f, 0.8f)
            verticalLineToRelative(-1.95f)
            curveToRelative(-0.9f, 0f, -1.4f, -0.25f, -2.05f, -0.6f)
            curveToRelative(-0.75f, -0.38f, -1.6f, -0.8f, -2.95f, -0.8f)
            close()
            moveTo(19.95f, 4.46f)
            curveToRelative(-0.75f, -0.38f, -1.58f, -0.8f, -2.95f, -0.8f)
            reflectiveCurveToRelative(-2.2f, 0.42f, -2.95f, 0.8f)
            curveToRelative(-0.65f, 0.32f, -1.18f, 0.6f, -2.05f, 0.6f)
            curveToRelative(-0.9f, 0f, -1.4f, -0.25f, -2.05f, -0.6f)
            curveToRelative(-0.75f, -0.37f, -1.57f, -0.8f, -2.95f, -0.8f)
            reflectiveCurveToRelative(-2.2f, 0.42f, -2.95f, 0.8f)
            curveToRelative(-0.65f, 0.33f, -1.17f, 0.6f, -2.05f, 0.6f)
            verticalLineToRelative(1.93f)
            curveToRelative(1.35f, 0f, 2.2f, -0.43f, 2.95f, -0.8f)
            curveToRelative(0.65f, -0.33f, 1.17f, -0.6f, 2.05f, -0.6f)
            reflectiveCurveToRelative(1.4f, 0.25f, 2.05f, 0.6f)
            curveToRelative(0.75f, 0.38f, 1.57f, 0.8f, 2.95f, 0.8f)
            reflectiveCurveToRelative(2.2f, -0.43f, 2.95f, -0.8f)
            curveToRelative(0.65f, -0.32f, 1.18f, -0.6f, 2.05f, -0.6f)
            curveToRelative(0.9f, 0f, 1.4f, 0.25f, 2.05f, 0.6f)
            curveToRelative(0.75f, 0.38f, 1.58f, 0.8f, 2.95f, 0.8f)
            lineTo(22.0f, 5.04f)
            curveToRelative(-0.9f, 0f, -1.4f, -0.25f, -2.05f, -0.58f)
            close()
            moveTo(17.0f, 8.09f)
            curveToRelative(-1.35f, 0f, -2.2f, 0.43f, -2.95f, 0.8f)
            curveToRelative(-0.65f, 0.35f, -1.15f, 0.6f, -2.05f, 0.6f)
            reflectiveCurveToRelative(-1.4f, -0.25f, -2.05f, -0.6f)
            curveToRelative(-0.75f, -0.38f, -1.57f, -0.8f, -2.95f, -0.8f)
            reflectiveCurveToRelative(-2.2f, 0.43f, -2.95f, 0.8f)
            curveToRelative(-0.65f, 0.35f, -1.15f, 0.6f, -2.05f, 0.6f)
            verticalLineToRelative(1.95f)
            curveToRelative(1.35f, 0f, 2.2f, -0.43f, 2.95f, -0.8f)
            curveToRelative(0.65f, -0.32f, 1.18f, -0.6f, 2.05f, -0.6f)
            reflectiveCurveToRelative(1.4f, 0.25f, 2.05f, 0.6f)
            curveToRelative(0.75f, 0.38f, 1.57f, 0.8f, 2.95f, 0.8f)
            reflectiveCurveToRelative(2.2f, -0.43f, 2.95f, -0.8f)
            curveToRelative(0.65f, -0.32f, 1.18f, -0.6f, 2.05f, -0.6f)
            curveToRelative(0.9f, 0f, 1.4f, 0.25f, 2.05f, 0.6f)
            curveToRelative(0.75f, 0.38f, 1.58f, 0.8f, 2.95f, 0.8f)
            lineTo(22.0f, 9.49f)
            curveToRelative(-0.9f, 0f, -1.4f, -0.25f, -2.05f, -0.6f)
            curveToRelative(-0.75f, -0.38f, -1.6f, -0.8f, -2.95f, -0.8f)
            close()
        }
    }
    val ContentCopy: ImageVector by materialVector("ContentCopy") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(16.0f, 1f)
            lineTo(4.0f, 1f)
            curveToRelative(-1.1f, 0f, -2.0f, 0.9f, -2.0f, 2f)
            verticalLineToRelative(14.0f)
            horizontalLineToRelative(2f)
            lineTo(4.0f, 3.0f)
            horizontalLineToRelative(12.0f)
            lineTo(16.0f, 1f)
            close()
            moveTo(19.0f, 5.0f)
            lineTo(8.0f, 5.0f)
            curveToRelative(-1.1f, 0f, -2.0f, 0.9f, -2.0f, 2f)
            verticalLineToRelative(14.0f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(11.0f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f)
            lineTo(21.0f, 7.0f)
            curveToRelative(0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            close()
            moveTo(19.0f, 21.0f)
            lineTo(8.0f, 21.0f)
            lineTo(8.0f, 7.0f)
            horizontalLineToRelative(11.0f)
            verticalLineToRelative(14.0f)
            close()
        }
    }
    val Description: ImageVector by materialVector("Description") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(8.0f, 16.0f)
            horizontalLineToRelative(8.0f)
            verticalLineToRelative(2f)
            lineTo(8.0f, 18.0f)
            close()
            moveTo(8.0f, 12.0f)
            horizontalLineToRelative(8.0f)
            verticalLineToRelative(2f)
            lineTo(8.0f, 14.0f)
            close()
            moveTo(14.0f, 2f)
            lineTo(6.0f, 2f)
            curveToRelative(-1.1f, 0f, -2.0f, 0.9f, -2.0f, 2f)
            verticalLineToRelative(16.0f)
            curveToRelative(0f, 1.1f, 0.89f, 2f, 1.99f, 2f)
            lineTo(18.0f, 22.0f)
            curveToRelative(1.1f, 0f, 2f, -0.9f, 2f, -2.0f)
            lineTo(20.0f, 8.0f)
            lineToRelative(-6.0f, -6.0f)
            close()
            moveTo(18.0f, 20.0f)
            lineTo(6.0f, 20.0f)
            lineTo(6.0f, 4.0f)
            horizontalLineToRelative(7.0f)
            verticalLineToRelative(5.0f)
            horizontalLineToRelative(5.0f)
            verticalLineToRelative(11.0f)
            close()
        }
    }
    val Tv: ImageVector by materialVector("Tv") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(21.0f, 3.0f)
            lineTo(3.0f, 3.0f)
            curveToRelative(-1.1f, 0f, -2.0f, 0.9f, -2.0f, 2f)
            verticalLineToRelative(12.0f)
            curveToRelative(0f, 1.1f, 0.9f, 2f, 2f, 2f)
            horizontalLineToRelative(5.0f)
            verticalLineToRelative(2f)
            horizontalLineToRelative(8.0f)
            verticalLineToRelative(-2.0f)
            horizontalLineToRelative(5.0f)
            curveToRelative(1.1f, 0f, 1.99f, -0.9f, 1.99f, -2.0f)
            lineTo(23.0f, 5.0f)
            curveToRelative(0f, -1.1f, -0.9f, -2.0f, -2.0f, -2.0f)
            close()
            moveTo(21.0f, 17.0f)
            lineTo(3.0f, 17.0f)
            lineTo(3.0f, 5.0f)
            horizontalLineToRelative(18.0f)
            verticalLineToRelative(12.0f)
            close()
        }
    }
    val MaterialFavoriteFilled: ImageVector by materialVector("Favorite") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12.0f, 21.35f)
            lineToRelative(-1.45f, -1.32f)
            curveTo(5.4f, 15.36f, 2f, 12.28f, 2f, 8.5f)
            curveTo(2f, 5.42f, 4.42f, 3.0f, 7.5f, 3.0f)
            curveToRelative(1.74f, 0f, 3.41f, 0.81f, 4.5f, 2.09f)
            curveTo(13.09f, 3.81f, 14.76f, 3.0f, 16.5f, 3.0f)
            curveTo(19.58f, 3.0f, 22.0f, 5.42f, 22.0f, 8.5f)
            curveToRelative(0f, 3.78f, -3.4f, 6.86f, -8.55f, 11.54f)
            lineTo(12.0f, 21.35f)
            close()
        }
    }
    val KeyboardArrowDown: ImageVector by materialVector("KeyboardArrowDown") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(7.41f, 8.59f)
            lineTo(12.0f, 13.17f)
            lineToRelative(4.59f, -4.58f)
            lineTo(18.0f, 10.0f)
            lineToRelative(-6.0f, 6.0f)
            lineToRelative(-6.0f, -6.0f)
            lineToRelative(1.41f, -1.41f)
            close()
        }
    }

    private fun materialVector(
        name: String,
        autoMirror: Boolean = false,
        build: ImageVector.Builder.() -> Unit,
    ): Lazy<ImageVector> = lazy {
        ImageVector.Builder("App$name", 24.dp, 24.dp, 24f, 24f, autoMirror = autoMirror).apply(build).build()
    }

    private fun vector(
        name: String,
        viewport: Float = 24f,
        translateY: Float = 0f,
        autoMirror: Boolean = false,
        defaultStroke: Float = 0f,
        draw: IconPaths.() -> Unit,
    ): Lazy<ImageVector> = lazy {
        val builder = ImageVector.Builder("App$name", 24.dp, 24.dp, viewport, viewport, autoMirror = autoMirror)
        if (translateY != 0f) builder.addGroup(translationY = translateY)
        IconPaths(builder, defaultStroke).draw()
        if (translateY != 0f) builder.clearGroup()
        builder.build()
    }

    private class IconPaths(private val builder: ImageVector.Builder, private val defaultStroke: Float) {
        fun shape(
            data: String,
            filled: Boolean = true,
            stroke: Float = defaultStroke,
            cap: StrokeCap = StrokeCap.Round,
            join: StrokeJoin = StrokeJoin.Round,
            fillType: PathFillType = PathFillType.NonZero,
        ) {
            val ink = SolidColor(Color.Black)
            builder.addPath(
                pathData = PathParser().parsePathString(data).toNodes(),
                pathFillType = fillType,
                fill = ink.takeIf { filled },
                stroke = ink.takeIf { stroke > 0f },
                strokeLineWidth = stroke,
                strokeLineCap = cap,
                strokeLineJoin = join,
            )
        }
    }
}
