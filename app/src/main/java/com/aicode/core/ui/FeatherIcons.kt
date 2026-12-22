package com.aicode.core.ui

import androidx.compose.ui.graphics.vector.ImageVector
import compose.icons.FeatherIcons
import compose.icons.feathericons.Activity
import compose.icons.feathericons.Airplay
import compose.icons.feathericons.AlertCircle
import compose.icons.feathericons.AlertOctagon
import compose.icons.feathericons.AlertTriangle
import compose.icons.feathericons.AlignCenter
import compose.icons.feathericons.AlignJustify
import compose.icons.feathericons.AlignLeft
import compose.icons.feathericons.AlignRight
import compose.icons.feathericons.Anchor
import compose.icons.feathericons.Aperture
import compose.icons.feathericons.Archive
import compose.icons.feathericons.ArrowDown
import compose.icons.feathericons.ArrowDownCircle
import compose.icons.feathericons.ArrowDownLeft
import compose.icons.feathericons.ArrowDownRight
import compose.icons.feathericons.ArrowLeft
import compose.icons.feathericons.ArrowLeftCircle
import compose.icons.feathericons.ArrowRight
import compose.icons.feathericons.ArrowRightCircle
import compose.icons.feathericons.ArrowUp
import compose.icons.feathericons.ArrowUpCircle
import compose.icons.feathericons.ArrowUpLeft
import compose.icons.feathericons.ArrowUpRight
import compose.icons.feathericons.AtSign
import compose.icons.feathericons.Award
import compose.icons.feathericons.BarChart
import compose.icons.feathericons.BarChart2
import compose.icons.feathericons.Battery
import compose.icons.feathericons.BatteryCharging
import compose.icons.feathericons.Bell
import compose.icons.feathericons.BellOff
import compose.icons.feathericons.Bluetooth
import compose.icons.feathericons.Bold
import compose.icons.feathericons.Book
import compose.icons.feathericons.BookOpen
import compose.icons.feathericons.Bookmark
import compose.icons.feathericons.Box
import compose.icons.feathericons.Briefcase
import compose.icons.feathericons.Calendar
import compose.icons.feathericons.Camera
import compose.icons.feathericons.CameraOff
import compose.icons.feathericons.Cast
import compose.icons.feathericons.Check
import compose.icons.feathericons.CheckCircle
import compose.icons.feathericons.CheckSquare
import compose.icons.feathericons.ChevronDown
import compose.icons.feathericons.ChevronLeft
import compose.icons.feathericons.ChevronRight
import compose.icons.feathericons.ChevronUp
import compose.icons.feathericons.ChevronsDown
import compose.icons.feathericons.ChevronsLeft
import compose.icons.feathericons.ChevronsRight
import compose.icons.feathericons.ChevronsUp
import compose.icons.feathericons.Chrome
import compose.icons.feathericons.Circle
import compose.icons.feathericons.Clipboard
import compose.icons.feathericons.Clock
import compose.icons.feathericons.Cloud
import compose.icons.feathericons.CloudDrizzle
import compose.icons.feathericons.CloudLightning
import compose.icons.feathericons.CloudOff
import compose.icons.feathericons.CloudRain
import compose.icons.feathericons.CloudSnow
import compose.icons.feathericons.Code
import compose.icons.feathericons.Codepen
import compose.icons.feathericons.Codesandbox
import compose.icons.feathericons.Coffee
import compose.icons.feathericons.Columns
import compose.icons.feathericons.Command
import compose.icons.feathericons.Compass
import compose.icons.feathericons.Copy
import compose.icons.feathericons.CornerDownLeft
import compose.icons.feathericons.CornerDownRight
import compose.icons.feathericons.CornerLeftDown
import compose.icons.feathericons.CornerLeftUp
import compose.icons.feathericons.CornerRightDown
import compose.icons.feathericons.CornerRightUp
import compose.icons.feathericons.CornerUpLeft
import compose.icons.feathericons.CornerUpRight
import compose.icons.feathericons.Cpu
import compose.icons.feathericons.CreditCard
import compose.icons.feathericons.Crop
import compose.icons.feathericons.Crosshair
import compose.icons.feathericons.Database
import compose.icons.feathericons.Delete
import compose.icons.feathericons.Disc
import compose.icons.feathericons.Divide
import compose.icons.feathericons.DivideCircle
import compose.icons.feathericons.DivideSquare
import compose.icons.feathericons.DollarSign
import compose.icons.feathericons.Download
import compose.icons.feathericons.DownloadCloud
import compose.icons.feathericons.Dribbble
import compose.icons.feathericons.Droplet
import compose.icons.feathericons.Edit
import compose.icons.feathericons.Edit2
import compose.icons.feathericons.Edit3
import compose.icons.feathericons.ExternalLink
import compose.icons.feathericons.Eye
import compose.icons.feathericons.EyeOff
import compose.icons.feathericons.Facebook
import compose.icons.feathericons.FastForward
import compose.icons.feathericons.Feather
import compose.icons.feathericons.Figma
import compose.icons.feathericons.File
import compose.icons.feathericons.FileMinus
import compose.icons.feathericons.FilePlus
import compose.icons.feathericons.FileText
import compose.icons.feathericons.Film
import compose.icons.feathericons.Filter
import compose.icons.feathericons.Flag
import compose.icons.feathericons.Folder
import compose.icons.feathericons.FolderMinus
import compose.icons.feathericons.FolderPlus
import compose.icons.feathericons.Framer
import compose.icons.feathericons.Frown
import compose.icons.feathericons.Gift
import compose.icons.feathericons.GitBranch
import compose.icons.feathericons.GitCommit
import compose.icons.feathericons.GitMerge
import compose.icons.feathericons.GitPullRequest
import compose.icons.feathericons.Github
import compose.icons.feathericons.Gitlab
import compose.icons.feathericons.Globe
import compose.icons.feathericons.Grid
import compose.icons.feathericons.HardDrive
import compose.icons.feathericons.Hash
import compose.icons.feathericons.Headphones
import compose.icons.feathericons.Heart
import compose.icons.feathericons.HelpCircle
import compose.icons.feathericons.Hexagon
import compose.icons.feathericons.Home
import compose.icons.feathericons.Image
import compose.icons.feathericons.Inbox
import compose.icons.feathericons.Info
import compose.icons.feathericons.Instagram
import compose.icons.feathericons.Italic
import compose.icons.feathericons.Key
import compose.icons.feathericons.Layers
import compose.icons.feathericons.Layout
import compose.icons.feathericons.LifeBuoy
import compose.icons.feathericons.Link
import compose.icons.feathericons.Link2
import compose.icons.feathericons.Linkedin
import compose.icons.feathericons.List
import compose.icons.feathericons.Loader
import compose.icons.feathericons.Lock
import compose.icons.feathericons.LogIn
import compose.icons.feathericons.LogOut
import compose.icons.feathericons.Mail
import compose.icons.feathericons.Map
import compose.icons.feathericons.MapPin
import compose.icons.feathericons.Maximize
import compose.icons.feathericons.Maximize2
import compose.icons.feathericons.Meh
import compose.icons.feathericons.Menu
import compose.icons.feathericons.MessageCircle
import compose.icons.feathericons.MessageSquare
import compose.icons.feathericons.Mic
import compose.icons.feathericons.MicOff
import compose.icons.feathericons.Minimize
import compose.icons.feathericons.Minimize2
import compose.icons.feathericons.Minus
import compose.icons.feathericons.MinusCircle
import compose.icons.feathericons.MinusSquare
import compose.icons.feathericons.Monitor
import compose.icons.feathericons.Moon
import compose.icons.feathericons.MoreHorizontal
import compose.icons.feathericons.MoreVertical
import compose.icons.feathericons.MousePointer
import compose.icons.feathericons.Move
import compose.icons.feathericons.Music
import compose.icons.feathericons.Navigation
import compose.icons.feathericons.Navigation2
import compose.icons.feathericons.Octagon
import compose.icons.feathericons.Package
import compose.icons.feathericons.Paperclip
import compose.icons.feathericons.Pause
import compose.icons.feathericons.PauseCircle
import compose.icons.feathericons.PenTool
import compose.icons.feathericons.Percent
import compose.icons.feathericons.Phone
import compose.icons.feathericons.PhoneCall
import compose.icons.feathericons.PhoneForwarded
import compose.icons.feathericons.PhoneIncoming
import compose.icons.feathericons.PhoneMissed
import compose.icons.feathericons.PhoneOff
import compose.icons.feathericons.PhoneOutgoing
import compose.icons.feathericons.PieChart
import compose.icons.feathericons.Play
import compose.icons.feathericons.PlayCircle
import compose.icons.feathericons.Plus
import compose.icons.feathericons.PlusCircle
import compose.icons.feathericons.PlusSquare
import compose.icons.feathericons.Pocket
import compose.icons.feathericons.Power
import compose.icons.feathericons.Printer
import compose.icons.feathericons.Radio
import compose.icons.feathericons.RefreshCcw
import compose.icons.feathericons.RefreshCw
import compose.icons.feathericons.Repeat
import compose.icons.feathericons.Rewind
import compose.icons.feathericons.RotateCcw
import compose.icons.feathericons.RotateCw
import compose.icons.feathericons.Rss
import compose.icons.feathericons.Save
import compose.icons.feathericons.Scissors
import compose.icons.feathericons.Search
import compose.icons.feathericons.Send
import compose.icons.feathericons.Server
import compose.icons.feathericons.Settings
import compose.icons.feathericons.Share
import compose.icons.feathericons.Share2
import compose.icons.feathericons.Shield
import compose.icons.feathericons.ShieldOff
import compose.icons.feathericons.ShoppingBag
import compose.icons.feathericons.ShoppingCart
import compose.icons.feathericons.Shuffle
import compose.icons.feathericons.Sidebar
import compose.icons.feathericons.SkipBack
import compose.icons.feathericons.SkipForward
import compose.icons.feathericons.Slack
import compose.icons.feathericons.Slash
import compose.icons.feathericons.Sliders
import compose.icons.feathericons.Smartphone
import compose.icons.feathericons.Smile
import compose.icons.feathericons.Speaker
import compose.icons.feathericons.Square
import compose.icons.feathericons.Star
import compose.icons.feathericons.StopCircle
import compose.icons.feathericons.Sun
import compose.icons.feathericons.Sunrise
import compose.icons.feathericons.Sunset
import compose.icons.feathericons.Tablet
import compose.icons.feathericons.Tag
import compose.icons.feathericons.Target
import compose.icons.feathericons.Terminal
import compose.icons.feathericons.Thermometer
import compose.icons.feathericons.ThumbsDown
import compose.icons.feathericons.ThumbsUp
import compose.icons.feathericons.ToggleLeft
import compose.icons.feathericons.ToggleRight
import compose.icons.feathericons.Tool
import compose.icons.feathericons.Trash
import compose.icons.feathericons.Trash2
import compose.icons.feathericons.Trello
import compose.icons.feathericons.TrendingDown
import compose.icons.feathericons.TrendingUp
import compose.icons.feathericons.Triangle
import compose.icons.feathericons.Truck
import compose.icons.feathericons.Tv
import compose.icons.feathericons.Twitch
import compose.icons.feathericons.Twitter
import compose.icons.feathericons.Type
import compose.icons.feathericons.Umbrella
import compose.icons.feathericons.Underline
import compose.icons.feathericons.Unlock
import compose.icons.feathericons.Upload
import compose.icons.feathericons.UploadCloud
import compose.icons.feathericons.User
import compose.icons.feathericons.UserCheck
import compose.icons.feathericons.UserMinus
import compose.icons.feathericons.UserPlus
import compose.icons.feathericons.UserX
import compose.icons.feathericons.Users
import compose.icons.feathericons.Video
import compose.icons.feathericons.VideoOff
import compose.icons.feathericons.Voicemail
import compose.icons.feathericons.Volume
import compose.icons.feathericons.Volume1
import compose.icons.feathericons.Volume2
import compose.icons.feathericons.VolumeX
import compose.icons.feathericons.Watch
import compose.icons.feathericons.Wifi
import compose.icons.feathericons.WifiOff
import compose.icons.feathericons.Wind
import compose.icons.feathericons.X
import compose.icons.feathericons.XCircle
import compose.icons.feathericons.XOctagon
import compose.icons.feathericons.XSquare
import compose.icons.feathericons.Youtube
import compose.icons.feathericons.Zap
import compose.icons.feathericons.ZapOff
import compose.icons.feathericons.ZoomIn
import compose.icons.feathericons.ZoomOut

/** 由 scripts/gen-feather-icon-registry.py 从 compose-icons feather 生成的全量名称映射，勿手改。 */

private val DASH_RUNS = Regex("-+")

/** 归一化图标名：大小写、下划线与空格不敏感，`BarChart2`、`bar-chart-2` 与 `barChart2` 等价。 */
internal fun featherIconName(raw: String): String {
    val sb = StringBuilder()
    raw.trim().forEach { ch ->
        when {
            ch == '_' || ch == ' ' || ch == '-' -> sb.append('-')
            ch.isUpperCase() -> { sb.append('-'); sb.append(ch.lowercaseChar()) }
            ch.isDigit() -> { sb.append('-'); sb.append(ch) }
            else -> sb.append(ch)
        }
    }
    return sb.toString().replace(DASH_RUNS, "-").trim('-')
}

/** 按名称查 Feather 图标；未知名称返回 null。 */
fun featherIcon(raw: String): ImageVector? = when (featherIconName(raw)) {
    "activity" -> FeatherIcons.Activity
    "airplay" -> FeatherIcons.Airplay
    "alert-circle" -> FeatherIcons.AlertCircle
    "alert-octagon" -> FeatherIcons.AlertOctagon
    "alert-triangle" -> FeatherIcons.AlertTriangle
    "align-center" -> FeatherIcons.AlignCenter
    "align-justify" -> FeatherIcons.AlignJustify
    "align-left" -> FeatherIcons.AlignLeft
    "align-right" -> FeatherIcons.AlignRight
    "anchor" -> FeatherIcons.Anchor
    "aperture" -> FeatherIcons.Aperture
    "archive" -> FeatherIcons.Archive
    "arrow-down" -> FeatherIcons.ArrowDown
    "arrow-down-circle" -> FeatherIcons.ArrowDownCircle
    "arrow-down-left" -> FeatherIcons.ArrowDownLeft
    "arrow-down-right" -> FeatherIcons.ArrowDownRight
    "arrow-left" -> FeatherIcons.ArrowLeft
    "arrow-left-circle" -> FeatherIcons.ArrowLeftCircle
    "arrow-right" -> FeatherIcons.ArrowRight
    "arrow-right-circle" -> FeatherIcons.ArrowRightCircle
    "arrow-up" -> FeatherIcons.ArrowUp
    "arrow-up-circle" -> FeatherIcons.ArrowUpCircle
    "arrow-up-left" -> FeatherIcons.ArrowUpLeft
    "arrow-up-right" -> FeatherIcons.ArrowUpRight
    "at-sign" -> FeatherIcons.AtSign
    "award" -> FeatherIcons.Award
    "bar-chart" -> FeatherIcons.BarChart
    "bar-chart-2" -> FeatherIcons.BarChart2
    "battery" -> FeatherIcons.Battery
    "battery-charging" -> FeatherIcons.BatteryCharging
    "bell" -> FeatherIcons.Bell
    "bell-off" -> FeatherIcons.BellOff
    "bluetooth" -> FeatherIcons.Bluetooth
    "bold" -> FeatherIcons.Bold
    "book" -> FeatherIcons.Book
    "book-open" -> FeatherIcons.BookOpen
    "bookmark" -> FeatherIcons.Bookmark
    "box" -> FeatherIcons.Box
    "briefcase" -> FeatherIcons.Briefcase
    "calendar" -> FeatherIcons.Calendar
    "camera" -> FeatherIcons.Camera
    "camera-off" -> FeatherIcons.CameraOff
    "cast" -> FeatherIcons.Cast
    "check" -> FeatherIcons.Check
    "check-circle" -> FeatherIcons.CheckCircle
    "check-square" -> FeatherIcons.CheckSquare
    "chevron-down" -> FeatherIcons.ChevronDown
    "chevron-left" -> FeatherIcons.ChevronLeft
    "chevron-right" -> FeatherIcons.ChevronRight
    "chevron-up" -> FeatherIcons.ChevronUp
    "chevrons-down" -> FeatherIcons.ChevronsDown
    "chevrons-left" -> FeatherIcons.ChevronsLeft
    "chevrons-right" -> FeatherIcons.ChevronsRight
    "chevrons-up" -> FeatherIcons.ChevronsUp
    "chrome" -> FeatherIcons.Chrome
    "circle" -> FeatherIcons.Circle
    "clipboard" -> FeatherIcons.Clipboard
    "clock" -> FeatherIcons.Clock
    "cloud" -> FeatherIcons.Cloud
    "cloud-drizzle" -> FeatherIcons.CloudDrizzle
    "cloud-lightning" -> FeatherIcons.CloudLightning
    "cloud-off" -> FeatherIcons.CloudOff
    "cloud-rain" -> FeatherIcons.CloudRain
    "cloud-snow" -> FeatherIcons.CloudSnow
    "code" -> FeatherIcons.Code
    "codepen" -> FeatherIcons.Codepen
    "codesandbox" -> FeatherIcons.Codesandbox
    "coffee" -> FeatherIcons.Coffee
    "columns" -> FeatherIcons.Columns
    "command" -> FeatherIcons.Command
    "compass" -> FeatherIcons.Compass
    "copy" -> FeatherIcons.Copy
    "corner-down-left" -> FeatherIcons.CornerDownLeft
    "corner-down-right" -> FeatherIcons.CornerDownRight
    "corner-left-down" -> FeatherIcons.CornerLeftDown
    "corner-left-up" -> FeatherIcons.CornerLeftUp
    "corner-right-down" -> FeatherIcons.CornerRightDown
    "corner-right-up" -> FeatherIcons.CornerRightUp
    "corner-up-left" -> FeatherIcons.CornerUpLeft
    "corner-up-right" -> FeatherIcons.CornerUpRight
    "cpu" -> FeatherIcons.Cpu
    "credit-card" -> FeatherIcons.CreditCard
    "crop" -> FeatherIcons.Crop
    "crosshair" -> FeatherIcons.Crosshair
    "database" -> FeatherIcons.Database
    "delete" -> FeatherIcons.Delete
    "disc" -> FeatherIcons.Disc
    "divide" -> FeatherIcons.Divide
    "divide-circle" -> FeatherIcons.DivideCircle
    "divide-square" -> FeatherIcons.DivideSquare
    "dollar-sign" -> FeatherIcons.DollarSign
    "download" -> FeatherIcons.Download
    "download-cloud" -> FeatherIcons.DownloadCloud
    "dribbble" -> FeatherIcons.Dribbble
    "droplet" -> FeatherIcons.Droplet
    "edit" -> FeatherIcons.Edit
    "edit-2" -> FeatherIcons.Edit2
    "edit-3" -> FeatherIcons.Edit3
    "external-link" -> FeatherIcons.ExternalLink
    "eye" -> FeatherIcons.Eye
    "eye-off" -> FeatherIcons.EyeOff
    "facebook" -> FeatherIcons.Facebook
    "fast-forward" -> FeatherIcons.FastForward
    "feather" -> FeatherIcons.Feather
    "figma" -> FeatherIcons.Figma
    "file" -> FeatherIcons.File
    "file-minus" -> FeatherIcons.FileMinus
    "file-plus" -> FeatherIcons.FilePlus
    "file-text" -> FeatherIcons.FileText
    "film" -> FeatherIcons.Film
    "filter" -> FeatherIcons.Filter
    "flag" -> FeatherIcons.Flag
    "folder" -> FeatherIcons.Folder
    "folder-minus" -> FeatherIcons.FolderMinus
    "folder-plus" -> FeatherIcons.FolderPlus
    "framer" -> FeatherIcons.Framer
    "frown" -> FeatherIcons.Frown
    "gift" -> FeatherIcons.Gift
    "git-branch" -> FeatherIcons.GitBranch
    "git-commit" -> FeatherIcons.GitCommit
    "git-merge" -> FeatherIcons.GitMerge
    "git-pull-request" -> FeatherIcons.GitPullRequest
    "github" -> FeatherIcons.Github
    "gitlab" -> FeatherIcons.Gitlab
    "globe" -> FeatherIcons.Globe
    "grid" -> FeatherIcons.Grid
    "hard-drive" -> FeatherIcons.HardDrive
    "hash" -> FeatherIcons.Hash
    "headphones" -> FeatherIcons.Headphones
    "heart" -> FeatherIcons.Heart
    "help-circle" -> FeatherIcons.HelpCircle
    "hexagon" -> FeatherIcons.Hexagon
    "home" -> FeatherIcons.Home
    "image" -> FeatherIcons.Image
    "inbox" -> FeatherIcons.Inbox
    "info" -> FeatherIcons.Info
    "instagram" -> FeatherIcons.Instagram
    "italic" -> FeatherIcons.Italic
    "key" -> FeatherIcons.Key
    "layers" -> FeatherIcons.Layers
    "layout" -> FeatherIcons.Layout
    "life-buoy" -> FeatherIcons.LifeBuoy
    "link" -> FeatherIcons.Link
    "link-2" -> FeatherIcons.Link2
    "linkedin" -> FeatherIcons.Linkedin
    "list" -> FeatherIcons.List
    "loader" -> FeatherIcons.Loader
    "lock" -> FeatherIcons.Lock
    "log-in" -> FeatherIcons.LogIn
    "log-out" -> FeatherIcons.LogOut
    "mail" -> FeatherIcons.Mail
    "map" -> FeatherIcons.Map
    "map-pin" -> FeatherIcons.MapPin
    "maximize" -> FeatherIcons.Maximize
    "maximize-2" -> FeatherIcons.Maximize2
    "meh" -> FeatherIcons.Meh
    "menu" -> FeatherIcons.Menu
    "message-circle" -> FeatherIcons.MessageCircle
    "message-square" -> FeatherIcons.MessageSquare
    "mic" -> FeatherIcons.Mic
    "mic-off" -> FeatherIcons.MicOff
    "minimize" -> FeatherIcons.Minimize
    "minimize-2" -> FeatherIcons.Minimize2
    "minus" -> FeatherIcons.Minus
    "minus-circle" -> FeatherIcons.MinusCircle
    "minus-square" -> FeatherIcons.MinusSquare
    "monitor" -> FeatherIcons.Monitor
    "moon" -> FeatherIcons.Moon
    "more-horizontal" -> FeatherIcons.MoreHorizontal
    "more-vertical" -> FeatherIcons.MoreVertical
    "mouse-pointer" -> FeatherIcons.MousePointer
    "move" -> FeatherIcons.Move
    "music" -> FeatherIcons.Music
    "navigation" -> FeatherIcons.Navigation
    "navigation-2" -> FeatherIcons.Navigation2
    "octagon" -> FeatherIcons.Octagon
    "package" -> FeatherIcons.Package
    "paperclip" -> FeatherIcons.Paperclip
    "pause" -> FeatherIcons.Pause
    "pause-circle" -> FeatherIcons.PauseCircle
    "pen-tool" -> FeatherIcons.PenTool
    "percent" -> FeatherIcons.Percent
    "phone" -> FeatherIcons.Phone
    "phone-call" -> FeatherIcons.PhoneCall
    "phone-forwarded" -> FeatherIcons.PhoneForwarded
    "phone-incoming" -> FeatherIcons.PhoneIncoming
    "phone-missed" -> FeatherIcons.PhoneMissed
    "phone-off" -> FeatherIcons.PhoneOff
    "phone-outgoing" -> FeatherIcons.PhoneOutgoing
    "pie-chart" -> FeatherIcons.PieChart
    "play" -> FeatherIcons.Play
    "play-circle" -> FeatherIcons.PlayCircle
    "plus" -> FeatherIcons.Plus
    "plus-circle" -> FeatherIcons.PlusCircle
    "plus-square" -> FeatherIcons.PlusSquare
    "pocket" -> FeatherIcons.Pocket
    "power" -> FeatherIcons.Power
    "printer" -> FeatherIcons.Printer
    "radio" -> FeatherIcons.Radio
    "refresh-ccw" -> FeatherIcons.RefreshCcw
    "refresh-cw" -> FeatherIcons.RefreshCw
    "repeat" -> FeatherIcons.Repeat
    "rewind" -> FeatherIcons.Rewind
    "rotate-ccw" -> FeatherIcons.RotateCcw
    "rotate-cw" -> FeatherIcons.RotateCw
    "rss" -> FeatherIcons.Rss
    "save" -> FeatherIcons.Save
    "scissors" -> FeatherIcons.Scissors
    "search" -> FeatherIcons.Search
    "send" -> FeatherIcons.Send
    "server" -> FeatherIcons.Server
    "settings" -> FeatherIcons.Settings
    "share" -> FeatherIcons.Share
    "share-2" -> FeatherIcons.Share2
    "shield" -> FeatherIcons.Shield
    "shield-off" -> FeatherIcons.ShieldOff
    "shopping-bag" -> FeatherIcons.ShoppingBag
    "shopping-cart" -> FeatherIcons.ShoppingCart
    "shuffle" -> FeatherIcons.Shuffle
    "sidebar" -> FeatherIcons.Sidebar
    "skip-back" -> FeatherIcons.SkipBack
    "skip-forward" -> FeatherIcons.SkipForward
    "slack" -> FeatherIcons.Slack
    "slash" -> FeatherIcons.Slash
    "sliders" -> FeatherIcons.Sliders
    "smartphone" -> FeatherIcons.Smartphone
    "smile" -> FeatherIcons.Smile
    "speaker" -> FeatherIcons.Speaker
    "square" -> FeatherIcons.Square
    "star" -> FeatherIcons.Star
    "stop-circle" -> FeatherIcons.StopCircle
    "sun" -> FeatherIcons.Sun
    "sunrise" -> FeatherIcons.Sunrise
    "sunset" -> FeatherIcons.Sunset
    "tablet" -> FeatherIcons.Tablet
    "tag" -> FeatherIcons.Tag
    "target" -> FeatherIcons.Target
    "terminal" -> FeatherIcons.Terminal
    "thermometer" -> FeatherIcons.Thermometer
    "thumbs-down" -> FeatherIcons.ThumbsDown
    "thumbs-up" -> FeatherIcons.ThumbsUp
    "toggle-left" -> FeatherIcons.ToggleLeft
    "toggle-right" -> FeatherIcons.ToggleRight
    "tool" -> FeatherIcons.Tool
    "trash" -> FeatherIcons.Trash
    "trash-2" -> FeatherIcons.Trash2
    "trello" -> FeatherIcons.Trello
    "trending-down" -> FeatherIcons.TrendingDown
    "trending-up" -> FeatherIcons.TrendingUp
    "triangle" -> FeatherIcons.Triangle
    "truck" -> FeatherIcons.Truck
    "tv" -> FeatherIcons.Tv
    "twitch" -> FeatherIcons.Twitch
    "twitter" -> FeatherIcons.Twitter
    "type" -> FeatherIcons.Type
    "umbrella" -> FeatherIcons.Umbrella
    "underline" -> FeatherIcons.Underline
    "unlock" -> FeatherIcons.Unlock
    "upload" -> FeatherIcons.Upload
    "upload-cloud" -> FeatherIcons.UploadCloud
    "user" -> FeatherIcons.User
    "user-check" -> FeatherIcons.UserCheck
    "user-minus" -> FeatherIcons.UserMinus
    "user-plus" -> FeatherIcons.UserPlus
    "user-x" -> FeatherIcons.UserX
    "users" -> FeatherIcons.Users
    "video" -> FeatherIcons.Video
    "video-off" -> FeatherIcons.VideoOff
    "voicemail" -> FeatherIcons.Voicemail
    "volume" -> FeatherIcons.Volume
    "volume-1" -> FeatherIcons.Volume1
    "volume-2" -> FeatherIcons.Volume2
    "volume-x" -> FeatherIcons.VolumeX
    "watch" -> FeatherIcons.Watch
    "wifi" -> FeatherIcons.Wifi
    "wifi-off" -> FeatherIcons.WifiOff
    "wind" -> FeatherIcons.Wind
    "x" -> FeatherIcons.X
    "x-circle" -> FeatherIcons.XCircle
    "x-octagon" -> FeatherIcons.XOctagon
    "x-square" -> FeatherIcons.XSquare
    "youtube" -> FeatherIcons.Youtube
    "zap" -> FeatherIcons.Zap
    "zap-off" -> FeatherIcons.ZapOff
    "zoom-in" -> FeatherIcons.ZoomIn
    "zoom-out" -> FeatherIcons.ZoomOut
    else -> null
}
