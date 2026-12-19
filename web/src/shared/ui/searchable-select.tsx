import { useMemo, useRef, useState } from 'react'
import * as Popover from '@radix-ui/react-popover'
import { Check, ChevronDown, Search } from 'lucide-react'
import { getPortalContainer } from '@/shared/lib/portal-container'
import { cn } from '@/shared/lib/utils'
import { Input } from './input'

/** 单个可选项；`keywords` 参与检索但不展示，便于用原始码搜到本地化文案。 */
export interface SearchableSelectOption {
  value: string
  label: string
  keywords?: string
}

export interface SearchableSelectGroup {
  label?: string
  options: readonly SearchableSelectOption[]
}

interface SearchableSelectProps {
  value: string
  onValueChange: (value: string) => void
  groups: readonly SearchableSelectGroup[]
  placeholder?: string
  searchPlaceholder?: string
  emptyText?: string
  className?: string
  triggerClassName?: string
  searchAnalyticsId?: string
  id?: string
  'data-analytics-id'?: string
  'aria-label'?: string
}

interface FlatOption extends SearchableSelectOption {
  groupLabel?: string
}

/**
 * 可检索的下拉选择：Radix Popover 承载，输入框过滤选项，保留列表语义与键盘操作。
 *
 * 为什么不用 Radix Select：它的内置 typeahead 只能跳转，不能在列表内持续过滤；
 * 审计动作有上百个码，靠逐字跳转找不到目标。
 */
export function SearchableSelect({
  value,
  onValueChange,
  groups,
  placeholder,
  searchPlaceholder,
  emptyText,
  className,
  triggerClassName,
  searchAnalyticsId,
  id,
  'data-analytics-id': analyticsId,
  'aria-label': ariaLabel,
}: SearchableSelectProps) {
  const [open, setOpen] = useState(false)
  const [query, setQuery] = useState('')
  const [activeIndex, setActiveIndex] = useState(0)
  const optionRefs = useRef<(HTMLButtonElement | null)[]>([])

  const flat = useMemo<FlatOption[]>(
    () => groups.flatMap((group) => group.options.map((option) => ({ ...option, groupLabel: group.label }))),
    [groups]
  )

  const filtered = useMemo(() => {
    const needle = query.trim().toLowerCase()
    if (!needle) return flat
    return flat.filter((option) =>
      option.label.toLowerCase().includes(needle)
      || option.value.toLowerCase().includes(needle)
      || (option.keywords ?? '').toLowerCase().includes(needle)
    )
  }, [flat, query])

  const selected = flat.find((option) => option.value === value)

  const changeOpen = (next: boolean) => {
    setOpen(next)
    if (!next) {
      setQuery('')
      setActiveIndex(0)
    }
  }

  const choose = (next: string) => {
    onValueChange(next)
    changeOpen(false)
  }

  const moveActive = (step: number) => {
    if (filtered.length === 0) return
    const next = (activeIndex + step + filtered.length) % filtered.length
    setActiveIndex(next)
    optionRefs.current[next]?.scrollIntoView({ block: 'nearest' })
  }

  return (
    <Popover.Root open={open} onOpenChange={changeOpen}>
      <Popover.Trigger asChild>
        <button
          type="button"
          id={id}
          role="combobox"
          aria-expanded={open}
          aria-haspopup="listbox"
          aria-label={ariaLabel}
          data-analytics-id={analyticsId}
          className={cn(
            'flex h-[var(--control-height)] w-full items-center justify-between gap-2 rounded-[var(--control-radius)] border border-border bg-background px-[var(--control-padding-x)] py-[var(--control-padding-y)] text-left text-[length:var(--control-font-size)] leading-[var(--control-line-height)] text-foreground',
            'transition-[border-color,background-color] duration-150 ease-out hover:bg-accent/50 focus:[outline:none] focus:border-ring focus:bg-card',
            'disabled:cursor-not-allowed disabled:opacity-50',
            triggerClassName
          )}
        >
          <span className={cn('truncate', !selected && 'text-muted-foreground')}>{selected?.label ?? placeholder}</span>
          <ChevronDown className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
        </button>
      </Popover.Trigger>
      <Popover.Portal container={getPortalContainer()}>
        <Popover.Content
          align="start"
          sideOffset={4}
          collisionPadding={12}
          className={cn(
            'z-50 flex max-h-[min(22rem,var(--radix-popover-content-available-height))] w-[min(24rem,calc(100vw-1.5rem))] flex-col overflow-hidden rounded-lg border border-border bg-popover text-popover-foreground shadow-md outline-none',
            className
          )}
          onOpenAutoFocus={(event) => {
            // 焦点交给检索框，列表第一项由 aria-activedescendant 表达。
            const input = (event.currentTarget as HTMLElement | null)?.querySelector('input')
            if (input) {
              event.preventDefault()
              input.focus()
            }
          }}
        >
          <div className="flex items-center gap-2 border-b border-border p-2">
            <Search className="h-4 w-4 shrink-0 text-muted-foreground" aria-hidden="true" />
            <Input
              data-analytics-id={searchAnalyticsId}
              value={query}
              placeholder={searchPlaceholder}
              aria-label={searchPlaceholder}
              className="h-8 border-none bg-transparent px-0 focus:border-none focus:bg-transparent"
              onChange={(event) => {
                setQuery(event.target.value)
                setActiveIndex(0)
              }}
              onKeyDown={(event) => {
                if (event.key === 'ArrowDown') {
                  event.preventDefault()
                  moveActive(1)
                } else if (event.key === 'ArrowUp') {
                  event.preventDefault()
                  moveActive(-1)
                } else if (event.key === 'Enter') {
                  event.preventDefault()
                  const option = filtered[activeIndex]
                  if (option) choose(option.value)
                }
              }}
            />
          </div>
          {filtered.length === 0 ? (
            <p className="px-3 py-4 text-sm text-muted-foreground">{emptyText}</p>
          ) : (
            <div role="listbox" className="min-h-0 flex-1 overflow-y-auto p-1">
              {filtered.map((option, index) => {
                const isSelected = option.value === value
                const showGroup = option.groupLabel && (index === 0 || filtered[index - 1]?.groupLabel !== option.groupLabel)
                return (
                  <div key={option.value || '__all__'}>
                    {showGroup && (
                      <p className="px-2 pb-1 pt-2 text-xs font-semibold text-muted-foreground">{option.groupLabel}</p>
                    )}
                    <button
                      type="button"
                      role="option"
                      ref={(node) => { optionRefs.current[index] = node }}
                      aria-selected={isSelected}
                      data-active={index === activeIndex ? 'true' : undefined}
                      className={cn(
                        'flex w-full cursor-pointer items-center gap-2 rounded-md py-2 pl-2 pr-8 text-left text-sm outline-none',
                        'data-[active=true]:bg-accent data-[active=true]:text-accent-foreground'
                      )}
                      onMouseEnter={() => setActiveIndex(index)}
                      onClick={() => choose(option.value)}
                    >
                      <span className="flex h-4 w-4 shrink-0 items-center justify-center">
                        {isSelected && <Check className="h-4 w-4" aria-hidden="true" />}
                      </span>
                      <span className="truncate">{option.label}</span>
                    </button>
                  </div>
                )
              })}
            </div>
          )}
        </Popover.Content>
      </Popover.Portal>
    </Popover.Root>
  )
}
