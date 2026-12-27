import { useTranslation } from 'react-i18next'

import type { PublishedProcessVersionDetail } from '@/operate/api/publishedVersions'

export function PinnedCalls({
  bindings,
}: {
  bindings: PublishedProcessVersionDetail['callBindings']
}) {
  const { t } = useTranslation()
  return (
    <section aria-label={t('publishedVersion.callBindings')}>
      <h4>{t('publishedVersion.callBindings')}</h4>
      <ul>
        {bindings.map((binding) => (
          <li key={binding.callSiteId}>
            <code>{binding.callSiteId}</code>: {binding.namespace}/{binding.processCode}@
            {binding.version}
          </li>
        ))}
      </ul>
    </section>
  )
}
