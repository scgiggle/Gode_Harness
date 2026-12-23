import type { SVGProps } from "react";

/** 带圆弧凹凸边缘的单块拼图。 */
export function PluginIcon({
  size = 21,
  strokeWidth = 1.8,
  ...props
}: SVGProps<SVGSVGElement> & { size?: number }) {
  return (
    <svg
      width={size}
      height={size}
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth={strokeWidth}
      strokeLinecap="round"
      strokeLinejoin="round"
      aria-hidden="true"
      {...props}
    >
      <path
        d="M6 5H9.4C10.2 5 10.4 4.6 10.1 4C8.9 1.2 15.1 1.2 13.9 4C13.6 4.6 13.8 5 14.6 5H18Q19 5 19 6V9.4C19 10.2 19.4 10.4 20 10.1C22.8 8.9 22.8 15.1 20 13.9C19.4 13.6 19 13.8 19 14.6V18Q19 19 18 19H14.6C13.8 19 13.6 18.6 13.9 18C15.1 15.2 8.9 15.2 10.1 18C10.4 18.6 10.2 19 9.4 19H6Q5 19 5 18V14.6C5 13.8 5.4 13.6 6 13.9C8.8 15.1 8.8 8.9 6 10.1C5.4 10.4 5 10.2 5 9.4V6Q5 5 6 5Z"
      />
    </svg>
  );
}
