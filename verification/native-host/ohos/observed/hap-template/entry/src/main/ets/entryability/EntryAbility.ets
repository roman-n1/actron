import { UIAbility } from '@kit.AbilityKit';
import { window } from '@kit.ArkUI';
export default class EntryAbility extends UIAbility {
  onWindowStageCreate(stage: window.WindowStage): void {
    try {
      stage.loadContent('pages/ObservedSmokePage', (err) => {
        if (err.code !== 0) {
          console.error('Actron page load failed: ' + err.code);
        }
      });
    } catch (error) {
      console.error('Actron page could not be loaded');
    }
  }
}
