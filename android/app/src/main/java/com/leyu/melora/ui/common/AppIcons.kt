package com.leyu.melora.ui.common

/** 章节顺序使用长短条，和本地歌曲的字母排序区分。 */
internal val ChapterAscendingIcon by lazy {
    lineIcon("ChapterAscending", "M5.5 20V4M2.3 7.3 5.5 4l3.2 3.3M12 5h9M12 12h6M12 19h3", width = 2.3f)
}

internal val ChapterDescendingIcon by lazy {
    lineIcon("ChapterDescending", "M5.5 4v16M2.3 16.7 5.5 20l3.2-3.3M12 5h3M12 12h6M12 19h9", width = 2.3f)
}
