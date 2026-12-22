/** 与 Android 关于页共用岛屿轮廓，底色由设置卡片提供。 */
export function AboutLandscape() {
  return (
    <svg
      className="about-landscape"
      viewBox="167 57 211 107"
      preserveAspectRatio="none"
      aria-hidden="true"
      focusable="false"
    >
      <path
        fill="var(--island-far)"
        d="M167 165 Q214 147 248 114 C269 94 274 91 291 100 C312 112 317 103 333 87 Q361 58 386 57V173H167Z"
      />
      <path
        fill="var(--island-middle)"
        d="M190 176 Q234 140 269 135 C304 131 330 87 354 98 Q363 102 388 116L390 170Z"
      />
      <path fill="var(--island-near)" d="M256 165 C285 136 314 152 341 130 Q357 115 384 116V171Z" />
      <path
        d="M200 167 C231 127 250 116 282 118 C317 121 327 74 379 76"
        fill="none"
        stroke="var(--island-line)"
        strokeWidth="1.1"
        vectorEffect="non-scaling-stroke"
      />
    </svg>
  )
}
