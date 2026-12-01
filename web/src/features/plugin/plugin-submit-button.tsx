import { Link } from '@tanstack/react-router'
import { useId } from 'react'
import { useTranslation } from 'react-i18next'
import { Button, buttonVariants } from '@/shared/ui/button'
import { pluginSubmitDisabledHintKey } from './plugin-submit-capability'
import { usePluginSubmitCapability } from './publish-settings'

export function PluginSubmitDisabledHint({ id, reasonCode }: { id: string; reasonCode?: string | null }) {
  const { t } = useTranslation()
  return <p id={id} className="text-sm text-muted-foreground">{t(pluginSubmitDisabledHintKey(reasonCode))}</p>
}

export function PluginSubmitButton({ namespace }: { namespace?: string }) {
  const { t } = useTranslation()
  const query = usePluginSubmitCapability()
  const hintId = useId()
  const scope = namespace ? query.data?.namespaces.find(space => space.namespace === namespace) : query.data
  const available = query.data?.available === true && scope?.available === true

  return (
    <div className="space-y-1">
      {available ? (
        <Link className={buttonVariants()} to="/dashboard/plugins/submit" search={{ namespace }}>{t('plugin.submit.title')}</Link>
      ) : (
        <Button disabled aria-describedby={hintId}>{t('plugin.submit.title')}</Button>
      )}
      {query.isPending ? <p id={hintId} role="status">{t('common.loading')}</p> : !available && (
        <PluginSubmitDisabledHint id={hintId} reasonCode={scope?.reasonCode ?? query.data?.reasonCode} />
      )}
    </div>
  )
}
