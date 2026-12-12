import Maia from './maia.js';
import { parseGo, parsePosition } from './utils.js';
import { Chess } from '../libraries/chessjs/chess.js';
import { maiaValueToCp, scoreMaiaCandidates } from '../maiaEvaluation.js';

class MaiaEngine {
  constructor(options = {}) {
		this.ready = false;
		this.options = {
			eloSelf: 1500,
			eloOppo: 1500,
			multipv: 1
		};

		this.currentFen = 'startpos';
		this.currentHistory = [new Chess().fen()];
		this.activeSearch = null;
		this.listen = options.onMessage || ((msg) => console.log(msg));

		this.maia = new Maia({
			model: options.model || new URL('./model/maia3_simplified.onnx', import.meta.url).href,
			modelVersion: options.modelVersion || '3',
			modelId: options.modelId,
			provider: options.provider,
			createPort: options.createPort,

			setStatus: (status) => {
				this.status = status;
				if(status === 'ready') {
					this.ready = true;
				}
				if(options.onStatus) options.onStatus(status);
			},

			setProgress: (progress) => {
				this.progress = progress;
				if(options.onProgress) options.onProgress(progress);
			},

			setError: (error) => {
				this.error = error;
				if(options.onError) options.onError(error);
			}
		});
	}

	async uci(line) {
		const tokens = line.trim().split(/\s+/);
		const cmd = tokens[0];

		switch(cmd) {
			case 'uci':
				this.listen('id name Maia 3');
				this.listen('id author CSSLab (+ A.C.A.S Developers)');
				this.listen('uciok');
				break;

			case 'isready':
				if(!this.ready) await this.init();
				this.listen('readyok');
				break;

			case 'ucinewgame':
				this.stop();
				this.currentFen = 'startpos';
				this.currentHistory = [new Chess().fen()];
				break;

			case 'setoption':
				if(line.includes('UCI_Elo')) {
					const val = parseInt(line.split('value')[1]);
					if(!isNaN(val)) this.options.eloSelf = val;
				}

                if(line.includes('Enemy_Elo')) {
					const val = parseInt(line.split('value')[1]);
					if(!isNaN(val)) this.options.eloOppo = val;
				}

				if(line.includes('MultiPV')) {
					const val = parseInt(line.split('value')[1]);
					if(!isNaN(val)) this.options.multipv = val;
				}

				if(line.includes('ACAS_LearningMode')) {
					this.options.learningMode = line.split('value')[1]?.trim() === 'true';
				}
                
				break;

			case 'position': {
				const position = parsePosition(line);
				this.stop();
				this.currentFen = position.fen;
				this.currentHistory = position.history;
				break;
			}

			case 'go':
				await this.search(line);
				break;

			case 'stop':
				this.stop();
				break;

			case 'd':
				this.listen(`Current FEN: ${this.currentFen}`);
				break;
		}
	}

	async search(line) {
		this.stop();
		const search = {};
		this.activeSearch = search;
		const { searchMoves } = parseGo(line);
		const fen = this.currentHistory[0];
		const positionHistory = [...this.currentHistory];
		const options = { ...this.options };
		try {
			if(!this.ready) await this.init();
			if(this.activeSearch !== search) return;
			const result = await this.evaluate(fen, options.eloSelf, options.eloOppo, positionHistory);
			if(this.activeSearch !== search) return;
			const allowed = searchMoves ? new Set(searchMoves) : null;
			const moves = Object.keys(result.policy).filter(move => !allowed || allowed.has(move));
			if(moves.length === 0) {
				this.finish(search, '(none)');
				return;
			}

			// Maia 3's public value is White-relative; UCI scores are mover-relative.
			const cp = maiaValueToCp(fen.split(' ')[1] === 'b' ? 1 - result.value : result.value);
			let candidateScores = null;
			if(options.learningMode) {
				try {
					const policy = Object.fromEntries(moves.map(move => [move, result.policy[move]]));
					candidateScores = await scoreMaiaCandidates(fen, policy, options.multipv, async nextFen => {
						if(this.activeSearch !== search) throw new Error('Search stopped');
						const reply = await this.evaluate(nextFen, options.eloOppo, options.eloSelf,
							[nextFen, ...positionHistory].slice(0, 8));
						return nextFen.split(' ')[1] === 'b' ? 1 - reply.value : reply.value;
					}, Chess);
				} catch(error) {
					if(this.activeSearch === search) console.warn('[Maia 3] Candidate evaluation unavailable:', error);
				}
			}
			if(this.activeSearch !== search) return;
			const limit = Math.min(20, Math.max(1, Number(options.multipv) || 1), moves.length);
			for(let i = 0; i < limit; i++) {
				const move = moves[i];
				const prob = (result.policy[move] * 100).toFixed(2);
				const candidate = candidateScores?.get(move);
				const score = candidate?.mate != null ? `mate ${candidate.mate}` : `cp ${candidate?.cp ?? cp}`;
				const root = candidate && cp !== null ? ` rootcp ${cp}` : '';
				if(candidate || cp !== null)
					this.listen(`info depth 1 seldepth 1 multipv ${i + 1} score ${score}${root} pv ${move} prob ${prob}`);
			}
			this.finish(search, moves[0]);
		} catch(error) {
			if(this.activeSearch !== search) return;
			this.activeSearch = null;
			throw error;
		}
	}

	stop() {
		if(this.activeSearch) {
			this.finish(this.activeSearch, '(none)');
			this.maia.worker?.cancelInference?.();
		}
	}

	finish(search, move) {
		if(this.activeSearch !== search) return;
		this.activeSearch = null;
		this.listen(`bestmove ${move}`);
	}

	async init() {
		if(!this.ready) {
			await this.download();
		}
	}

	async download() {
		return this.maia.downloadModel();
	}

	async evaluate(fen, eloSelf = 1500, eloOpp = 1500, history) {
		if(!this.ready) {
			await this.download();
		}
		return await this.maia.evaluateMaia3(fen, eloSelf, eloOpp,
			history ?? (fen === this.currentFen ? this.currentHistory : [fen]));
	}

	async bestMove(fen, eloSelf = 1500, eloOpp = 1500, history) {
		const result = await this.evaluate(fen, eloSelf, eloOpp, history);
		return Object.keys(result.policy)[0];
	}

	async evaluateBatch(fens, eloSelfs, eloOpps, histories) {
		if(!this.ready) {
			await this.download();
		}
		return await this.maia.batchEvaluateMaia3(fens, eloSelfs, eloOpps, histories);
	}

	getStatus() {
		return {
			ready: this.ready,
			status: this.status,
			progress: this.progress,
			error: this.error
		};
	}

	async getStorageInfo() {
		return await this.maia.getStorageInfo();
	}

	async clearStorage() {
		return await this.maia.clearStorage();
	}

	dispose(reason) {
		this.activeSearch = null;
		this.ready = false;
		this.maia.dispose(reason);
	}
}

export default MaiaEngine;
