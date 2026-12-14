const enLearn = {
  'examples.bookmarkedOnly': 'Bookmarked only',

  'examples.noBookmarks': 'No bookmarked examples in this catalog',

  'examples.noBookmarksHint': 'Bookmark an example from its details to find it here.',

  'examples.browseAll': 'Browse all examples',

  'examples.bookmarksUnavailable': 'Could not read bookmarks',

  'examples.bookmarksUnavailableHint':
    'Browser storage is unavailable. Retry reading bookmarks or turn off Bookmarked only to continue browsing.',

  'examples.resultsUnavailable': 'Matching count unavailable',

  'exampleActions.title': 'Bookmarks and sharing',

  'exampleActions.bookmark': 'Bookmark',

  'exampleActions.viewBookmarks': 'View bookmarks',

  'exampleActions.share': 'Share',

  'exampleActions.bookmarkAdded': 'Bookmarked',

  'exampleActions.bookmarkRemoved': 'Bookmark removed',

  'exampleActions.bookmarkSaveFailed': 'Could not save this bookmark. Please retry.',

  'exampleActions.linkCopied': 'Link copied',

  'exampleActions.copyFailed': 'Could not copy link',

  'exampleActions.shareSuccess': 'Shared',

  'examples.title': 'Examples',

  'examples.subtitle':
    'Explore data mappings, conditional routing, and parallel orchestration in real BPMN and TBBPM definitions. Inspect the source and open each example in the designer.',

  'examples.difficulty': 'Difficulty',

  'examples.category': 'Category',

  'examples.search': 'Search examples…',

  'examples.total': '{{count}} examples',

  'examples.notFound': 'No matching examples',

  'examples.startLearning': 'Open example',

  'examples.viewDetail': 'View details',

  'examples.learnWhat': 'You will learn',

  // Difficulty Levels

  'level.beginner': 'Introductory',

  'level.basic': 'Beginner',

  'level.intermediate': 'Intermediate',

  'level.advanced': 'Advanced',

  // Categories

  'category.basics': 'Basics',

  'category.business': 'Business',

  'category.approval': 'Approval',

  // Example Detail

  'detail.back': 'Back to examples',

  'detail.duration': '{{time}}',

  'detail.durationMinutes': '{{count}} minutes',

  'detail.difficulty': 'Difficulty: {{stars}}',

  'detail.difficultyValue': '{{value}} of 5 stars',

  'detail.format': 'Format: {{desc}}',

  'detail.tab.overview': 'Overview',

  'detail.tab.code': 'Code',

  'detail.tab.execute': 'Run',

  'detail.tab.docs': 'Docs',

  'detail.whatYouWillLearn': 'What you will learn',

  'detail.keyConcepts': 'Key concepts',
  'detail.explanation': 'How it works',
  'detail.nextSteps': 'Next steps',

  'detail.noCode': 'No source is available for this example.',

  // Execution

  'detail.openInDesigner': 'Open in designer',

  'detail.quickActions': 'Quick actions',

  // Operate Module - Monitoring

  'category.beginner': 'Getting started',

  'category.advanced': 'Advanced',

  // Sort

  'examples.modelType': 'Process type',

  'examples.sortBy': 'Sort by',

  // Detail - noDocs

  'detail.noDocs': 'No further details are available for this example.',

  // Logs extras

  'detail.downloadSuccess': 'Downloading “{{name}}”',

  'learning.progress': 'Progress',

  'learning.completed': 'Done',

  'learning.totalProgress': 'Overall progress',

  'learning.progressUnreadable': 'Saved learning progress could not be read from this browser.',

  'learning.progressTemporary':
    'New progress is temporary. Reloading or leaving this page may discard it.',

  'learning.markComplete': 'Mark as complete',

  // Table of contents

  'toc.title': 'On this page',

  // Related examples

  'examples.highlyRecommended': 'Recommended',

  'examples.viewAll': 'View all examples',

  // Related examples

  'examples.related': 'Related examples',

  'examples.noRelated': 'No related examples',

  'examples.totalCount': 'Total examples',

  // Example Navigation

  'exampleNav.prev': 'Previous',

  'exampleNav.next': 'Next',

  'exampleNav.progress': 'Example {{current}} of {{total}}',

  'exampleNav.navigationLabel': 'Example navigation',

  'exampleContent.learn.bpmn.branch-selection.name': 'BPMN Branch Selection',
  'exampleContent.learn.bpmn.branch-selection.description':
    'Change the input amount to see how an exclusive gateway chooses a branch, without running a Java action.',
  'exampleContent.learn.bpmn.branch-selection.overview':
    'Two conditional sequence flows lead to the same end event. There are no scripts, service actions, or external dependencies, so you can focus on routing. Run it in the engine or simulate it in your browser.',
  'exampleContent.learn.bpmn.branch-selection.whatYouWillLearn.0':
    'Declare a numeric process input',
  'exampleContent.learn.bpmn.branch-selection.whatYouWillLearn.1':
    'Select a sequence flow using a Java condition',
  'exampleContent.learn.bpmn.branch-selection.whatYouWillLearn.2':
    'Inspect the selected path and pause at a breakpoint in the browser',
  'exampleContent.learn.bpmn.branch-selection.keyConcepts.0': 'Input variables',
  'exampleContent.learn.bpmn.branch-selection.keyConcepts.1': 'Exclusive gateway',
  'exampleContent.learn.bpmn.branch-selection.keyConcepts.2': 'Sequence flows',
  'exampleContent.learn.bpmn.branch-selection.explanation':
    'The exclusive gateway selects High amount when amount is at least 100 and Standard amount otherwise. Open the designer, select Debug, enter {"amount":150} in the initial variables, and start browser simulation. The event log shows the selected sequence flow.',
  'exampleContent.learn.bpmn.branch-selection.nextSteps':
    'Reset and simulate again with {"amount":50}. Add a breakpoint at the decision gateway, start the simulation, and then continue. Use {} to see both the browser and Java engine apply the declared default of 150.',
  'exampleContent.learn.bpmn.branch-selection.documentation':
    'See the [BPMN format guide](https://github.com/alibaba/compileflow/blob/master/docs/en/specifications/process-formats.md) and [node support matrix](https://github.com/alibaba/compileflow/blob/master/docs/en/node-support.md).',

  'exampleContent.learn.tbbpm.greeting.name': 'TBBPM Greeting',

  'exampleContent.learn.tbbpm.greeting.description':
    'Follow the path from process input to return value through a script task and variable mappings.',
  'exampleContent.learn.tbbpm.greeting.overview':
    'One start node, one script task, and one end node. The script needs no application classes. Workbench Server includes the QLExpress extension for preflight checks; execution requires server preview to be enabled.',
  'exampleContent.learn.tbbpm.greeting.whatYouWillLearn.0':
    'Declare process input and return variables',
  'exampleContent.learn.tbbpm.greeting.whatYouWillLearn.1': 'Connect start, task, and end nodes',
  'exampleContent.learn.tbbpm.greeting.whatYouWillLearn.2':
    'Map a script result to a process return variable',
  'exampleContent.learn.tbbpm.greeting.keyConcepts.0': 'TBBPM definition',
  'exampleContent.learn.tbbpm.greeting.keyConcepts.1': 'Script action',
  'exampleContent.learn.tbbpm.greeting.keyConcepts.2': 'Return variable',
  'exampleContent.learn.tbbpm.greeting.explanation':
    'If `name` is omitted, the process uses the default value `World`. The QLExpress script creates the greeting, and its output mapping writes the result to the process return variable `message`.',
  'exampleContent.learn.tbbpm.greeting.nextSteps':
    'Run the flow with a custom `name`. Then change the default value and run it again without `name`. Compare the returned greetings.',
  'exampleContent.learn.tbbpm.greeting.documentation':
    'See the [TBBPM specification](https://github.com/alibaba/compileflow/blob/master/docs/en/specifications/tbbpm.md) and the [node support matrix](https://github.com/alibaba/compileflow/blob/master/docs/en/node-support.md).',

  'exampleContent.learn.bpmn.routing.name': 'BPMN Amount Routing',

  'exampleContent.learn.bpmn.routing.description':
    'Use an exclusive gateway to select a route based on an amount.',
  'exampleContent.learn.bpmn.routing.overview':
    'This flow selects a processing route synchronously based on the amount. The `manual-review` branch returns a route name; it does not create or persist a human task.',
  'exampleContent.learn.bpmn.routing.whatYouWillLearn.0':
    'Declare CompileFlow variables in BPMN extension elements',
  'exampleContent.learn.bpmn.routing.whatYouWillLearn.1':
    'Define mutually exclusive conditions on sequence flows',
  'exampleContent.learn.bpmn.routing.whatYouWillLearn.2':
    'Use Script Tasks to set the result for each route',
  'exampleContent.learn.bpmn.routing.keyConcepts.0': 'BPMN subset',
  'exampleContent.learn.bpmn.routing.keyConcepts.1': 'Exclusive gateway',
  'exampleContent.learn.bpmn.routing.keyConcepts.2': 'Script task',
  'exampleContent.learn.bpmn.routing.explanation':
    'The default amount is 150, which selects `manual-review` when no input is provided. An amount below 100 selects `automatic`. Both routes finish at the same end event.',
  'exampleContent.learn.bpmn.routing.nextSteps':
    'Run the process with `{"amount": 50}` and compare the returned `route`. Then make the automatic route the explicit default of the gateway and remove its condition. Both versions should select the same routes for non-null integer amounts.',
  'exampleContent.learn.bpmn.routing.documentation':
    'See the [Process model](https://github.com/alibaba/compileflow/blob/master/docs/en/architecture/process-model.md) for BPMN extension placement and supported-node rules.',

  'exampleContent.learn.tbbpm.parallel.name': 'TBBPM Parallel Calculation',

  'exampleContent.learn.tbbpm.parallel.description':
    'Run two independent calculations in parallel and return both results.',
  'exampleContent.learn.tbbpm.parallel.overview':
    'The calculations are independent and write to separate return variables. The join waits for both branches before the flow ends.',
  'exampleContent.learn.tbbpm.parallel.whatYouWillLearn.0':
    'Create parallel branches and join them',
  'exampleContent.learn.tbbpm.parallel.whatYouWillLearn.1':
    'Store each branch output in a separate process variable',
  'exampleContent.learn.tbbpm.parallel.whatYouWillLearn.2':
    'Use script actions without application class dependencies',
  'exampleContent.learn.tbbpm.parallel.keyConcepts.0': 'Parallel split',
  'exampleContent.learn.tbbpm.parallel.keyConcepts.1': 'Parallel join',
  'exampleContent.learn.tbbpm.parallel.keyConcepts.2': 'Branch output',
  'exampleContent.learn.tbbpm.parallel.explanation':
    'The parallel split schedules both calculations. The join waits for both branches to finish, and the result contains `leftResult=20` and `rightResult=22`.',
  'exampleContent.learn.tbbpm.parallel.nextSteps':
    'Replace one constant with an input variable, then compare the result with the same tasks arranged in sequence.',
  'exampleContent.learn.tbbpm.parallel.documentation':
    'See [Advanced Features](https://github.com/alibaba/compileflow/blob/master/docs/en/advanced-features.md) for concurrency behavior.',

  'exampleContent.learn.bpmn.script-task.name': 'BPMN Script Task',

  'exampleContent.learn.bpmn.script-task.description':
    'Write a script in a BPMN script task, configure its inputs, and map the result to a process variable.',
  'exampleContent.learn.bpmn.script-task.overview':
    'The script source is stored directly in the BPMN Script Task. CompileFlow extensions map its output to a process variable, so the example runs without external components or application classes.',
  'exampleContent.learn.bpmn.script-task.whatYouWillLearn.0':
    'Build the control flow with standard BPMN elements',
  'exampleContent.learn.bpmn.script-task.whatYouWillLearn.1':
    'Author QLExpress directly in a Script Task',
  'exampleContent.learn.bpmn.script-task.whatYouWillLearn.2':
    'Map script output to a process variable',
  'exampleContent.learn.bpmn.script-task.keyConcepts.0': 'Script task',
  'exampleContent.learn.bpmn.script-task.keyConcepts.1': '`scriptFormat` attribute',
  'exampleContent.learn.bpmn.script-task.keyConcepts.2': 'Output mapping',
  'exampleContent.learn.bpmn.script-task.explanation':
    'The Script Task runs the QLExpress script and maps its result, `completed`, to the process return variable `status`.',
  'exampleContent.learn.bpmn.script-task.nextSteps':
    'Add a process input variable and a corresponding script input mapping. To try the built-in Java executor, set `scriptFormat="java"` and replace the original script with `return "completed";`. Java scripts run with host JVM permissions; use only trusted source.',
  'exampleContent.learn.bpmn.script-task.documentation':
    'See the [extension guide](https://github.com/alibaba/compileflow/blob/master/docs/en/extension-guide.md) for supported action types and custom providers.',

  // Global search
} as const

export default enLearn
