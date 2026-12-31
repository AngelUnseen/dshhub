import { Search } from 'lucide-react'
import { Input } from '@/shared/ui/input'
import { Button } from '@/shared/ui/button'
import { useLabels } from './common'

export function TrajectoryToolbar({
  actualDuration, setActualDuration, actualTime, setActualTime,
  collapsible, collapsedTurns, collapsedAssistants, collapsedTools,
  onToggleAllTurns, onToggleAllAssistants, onToggleAllTools,
  search, setSearch, range, setRange,
}: {
  actualDuration: boolean
  setActualDuration: (v: boolean) => void
  actualTime: boolean
  setActualTime: (v: boolean) => void
  collapsible: { turns: number[]; assistants: string[]; tools: string[] }
  collapsedTurns: number[]
  collapsedAssistants: string[]
  collapsedTools: string[]
  onToggleAllTurns: () => void
  onToggleAllAssistants: () => void
  onToggleAllTools: () => void
  search: string
  setSearch: (v: string) => void
  range: unknown
  setRange: (v: null) => void
}) {
  const t = useLabels()
  const allTurnsCollapsed = collapsible.turns.length > 0 && collapsible.turns.every(turn => collapsedTurns.includes(turn))
  const allAssistantsCollapsed = collapsible.assistants.length > 0 && collapsible.assistants.every(id => collapsedAssistants.includes(id))
  const allToolsCollapsed = collapsible.tools.length > 0 && collapsible.tools.every(id => collapsedTools.includes(id))
  const action = (collapsed: boolean, name: string, text: 'turns' | 'calls' | 'subCalls', disabled: boolean, onClick: () => void) => (
    <Button size="xs" variant="ghost" disabled={disabled} aria-pressed={collapsed}
      aria-label={t(name)} title={t(name)} onClick={onClick}>
      <span aria-hidden="true">{collapsed ? '⊞' : '⊟'}</span>
      {t(text)}
    </Button>
  )
  return (
    <div role="toolbar" aria-label={t('trajectoryToolbar')} className="flex flex-wrap items-center gap-1 px-1.5 py-1 text-muted-foreground">
      <Button size="xs" variant={actualDuration ? 'secondary' : 'ghost'} aria-pressed={actualDuration}
        aria-label={t(actualDuration ? 'useEqualWidth' : 'useActualDuration')}
        title={t(actualDuration ? 'useEqualWidth' : 'useActualDuration')}
        onClick={() => setActualDuration(!actualDuration)}>
        <span aria-hidden="true">◷</span>{t('duration')}
      </Button>
      <button type="button" role="switch" aria-checked={actualTime} hidden
        onClick={() => setActualTime(!actualTime)}>
        {t('actualTime')}
      </button>
      {action(allTurnsCollapsed, allTurnsCollapsed ? 'expandTurns' : 'collapseTurns', 'turns', !collapsible.turns.length, onToggleAllTurns)}
      {action(allAssistantsCollapsed, allAssistantsCollapsed ? 'expandCalls' : 'collapseCalls', 'calls', !collapsible.assistants.length, onToggleAllAssistants)}
      {action(allToolsCollapsed, allToolsCollapsed ? 'expandSubCalls' : 'collapseSubCalls', 'subCalls', !collapsible.tools.length, onToggleAllTools)}
      <label className="relative ml-auto w-48 max-w-full">
        <Search size={13} className="absolute left-2 top-1/2 -translate-y-1/2" />
        <Input type="search" className="h-7 bg-muted/40 pl-7 text-xs" value={search}
          placeholder={t('searchRows')} aria-label={t('searchRows')}
          onChange={e => setSearch(e.target.value)} />
      </label>
      {!!range && (
        <Button variant="outline" size="xs" onClick={() => setRange(null)}>{t('clear')}</Button>
      )}
    </div>
  )
}
