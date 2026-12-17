/** 唱片、岛屿与帆船。只用于关于页，颜色跟随页面主题。 */
export function AboutLandscape() {
  return (
    <svg
      className="about-landscape"
      viewBox="0 0 720 260"
      preserveAspectRatio="xMidYMid slice"
      aria-hidden="true"
      focusable="false"
    >
      <defs>
        <linearGradient id="isle-sky" x2="0" y2="1">
          <stop stopColor="var(--sky)" />
          <stop offset=".62" stopColor="var(--haze)" />
        </linearGradient>
        <linearGradient id="isle-sea" x2="0" y2="1">
          <stop stopColor="var(--haze)" />
          <stop offset=".28" stopColor="var(--water)" />
          <stop offset="1" stopColor="var(--deep)" />
        </linearGradient>
        <radialGradient id="isle-glow">
          <stop stopColor="#ffdfb4" stopOpacity=".95" />
          <stop offset="1" stopColor="#ffdfb4" stopOpacity="0" />
        </radialGradient>
        <linearGradient id="isle-light" x2="0" y2="1">
          <stop stopColor="#fffbea" />
          <stop offset="1" stopColor="#ffbc83" />
        </linearGradient>
        <path id="isle-pine" d="M0 0l-4 14 2-1 -5 10 3-1 -5 11 8-2v5h2v-5l8 2 -5-11 3 1 -5-10 2 1Z" />
        <path id="isle-bird" d="M0 0Q7 0 10 5Q14 -1 22 -2Q14 1 10 8Q6 2 0 0" />
      </defs>
      <path fill="url(#isle-sky)" d="M0 0H720V165H0Z" />
      <ellipse cx="432" cy="154" rx="222" ry="153" fill="url(#isle-glow)" opacity=".68" />
      <g transform="translate(432 102)">
        <circle r="63" fill="url(#isle-light)" />
        <g fill="none" stroke="#fff" opacity=".55">
          {[25, 31, 36, 40, 46, 51, 56, 60].map((r) => (
            <circle key={r} r={r} strokeWidth=".85" />
          ))}
          <circle r="71" strokeOpacity=".6" />
          <circle r="82" strokeOpacity=".42" />
        </g>
        <circle r="19" fill="#fffcf1" opacity=".83" />
        <circle r="4" fill="#ffbf88" />
      </g>
      <g fill="var(--ridge)" opacity=".84">
        <use href="#isle-bird" transform="translate(296 73) rotate(-8) scale(.74)" />
        <use href="#isle-bird" transform="translate(320 50) rotate(8)" />
        <use href="#isle-bird" transform="translate(352 68) scale(.52)" />
      </g>
      <path
        fill="var(--mist)"
        d="M0 82L128 70 184 96 202 93 262 119 277 116 318 124 350 114 374 120 392 128 421 138 454 131 487 116 510 119 564 87 593 98 645 65 720 64V162H0Z"
      />
      <path
        fill="var(--hill)"
        d="M0 110L129 97 207 118 249 113 277 125 318 134 350 129 371 135 399 142 442 155H0ZM720 155V54L681 72 656 78 635 92 613 99 590 113 568 109 528 127 514 125 468 147 434 155Z"
      />
      <path fill="url(#isle-sea)" d="M0 154H720V260H0Z" />
      <path
        fill="var(--ridge)"
        d="M0 125L89 101 128 117 165 114 189 123 213 122 238 135 264 138 282 146 318 151 332 156 366 164 395 168Q229 174 0 167Z"
      />
      <path
        fill="var(--ridge)"
        d="M720 87L668 102 650 113 621 121 594 136 568 138 549 148 524 151 510 159 476 163Q575 171 720 166Z"
      />
      <path
        fill="var(--coast)"
        d="M720 111L692 124 678 129 664 140 629 148 615 158 584 165 556 170 535 177Q628 182 720 181Z"
      />
      <g fill="var(--coast)">
        {[658, 665, 672, 681, 689, 697, 706, 713, 721].map((x, i) => (
          <use
            key={x}
            href="#isle-pine"
            transform={`translate(${x} ${152 - i * 4}) scale(${[0.35, 0.48, 0.65, 0.44, 0.85, 0.66, 1.1, 0.61, 0.92][i]}) translate(0 -35)`}
          />
        ))}
      </g>
      <g fill="#fff5d3" opacity=".84">
        <path d="M401 158h59l-29 2zM409 163h46l-19 2zM392 170h73l-23 2zM416 176h53l-18 2zM397 182h51l-25 2zM412 190h69l-40 2zM387 201h58l-21 2zM410 214h55l-31 2zM395 231h72l-39 2z" />
      </g>
      <g fill="none" stroke="#ecf7ff" strokeWidth="1.4" strokeLinecap="round" opacity=".55">
        <path d="M266 181h60m4 0h19m-146 26h125m15 -11h45m-146 43h99m5 0h9m136-65h14m22 15h61m25 0h40m-76 24h123m-244 34h100m40-11h53M359 222h28" />
      </g>
      <g transform="translate(503 207)">
        <path d="M-15 0H14L9 4H-9Z" fill="#334b80" />
        <path d="M0-40V-3" stroke="#52638b" strokeWidth="1.3" />
        <path d="M-2-37Q-5-20-18-4H-2Z" fill="#fffdf2" />
        <path d="M2-29L14-4H2Z" fill="#ffdfaf" />
        <path d="M-9 6H8L4 8H-5Zm-4 5H6L1 13ZM-7 18H2L0 19Z" fill="#fff" opacity=".6" />
      </g>
      <g fill="var(--near)">
        <path d="M720 187L703 192 676 199 655 210 643 211 623 223 609 224 591 235 561 241 539 252 487 260H720Z" />
        {[609, 620, 630, 643, 652, 661, 670, 684, 695, 707, 716].map((x, i) => (
          <use
            key={x}
            href="#isle-pine"
            transform={`translate(${x} ${236 - i * 4}) scale(${[0.53, 0.75, 0.65, 1.2, 0.83, 1.48, 0.95, 1.84, 1.2, 2.08, 1.63][i]}) translate(0 -35)`}
          />
        ))}
      </g>
    </svg>
  )
}
