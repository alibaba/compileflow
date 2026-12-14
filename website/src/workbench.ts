export function designerLink(language: string, example: { model: string; id: string }) {
  const search = new URLSearchParams({
    modelType: example.model.toLowerCase(),
    exampleId: example.id,
    source: 'example',
  })
  return '/workbench/?lang=' + language + '#/build/designer?' + search
}
